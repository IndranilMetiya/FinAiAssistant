package com.finagent.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class InvestmentDetailService {
    private static final int MAX_PDF=2_000_000;
    private final JdbcTemplate jdbc;
    private final GmailService gmailService;
    private final AutoApprovalService preferences;
    private final RestClient gmail;
    private final RestClient python;

    public InvestmentDetailService(JdbcTemplate jdbc, GmailService gmailService,
                                   AutoApprovalService preferences, RestClient.Builder builder,
                                   @org.springframework.beans.factory.annotation.Value("${finpilot.ai-service.base-url}") String aiBaseUrl) {
        this.jdbc=jdbc; this.gmailService=gmailService; this.preferences=preferences;
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000); factory.setReadTimeout(25000);
        gmail=builder.clone().baseUrl("https://gmail.googleapis.com").requestFactory(factory).build();
        python=builder.clone().baseUrl(aiBaseUrl).requestFactory(factory).build();
    }

    private record Notice(Long id,String message,Long matched) {}
    public record ScanItem(Long id,String status) {}
    public record ScanPage(List<ScanItem> results,Long nextAfterId) {}
    public record Detail(Long id,String institution,String noticeType,OffsetDateTime receivedAt,
                         String extractionStatus,String extractionSource,String pdfStatus,String schemeName,
                         BigDecimal amount,LocalDate transactionDate,BigDecimal nav,BigDecimal units,
                         Long matchedTransactionId) {}
    public record Match(Long id,String merchant,BigDecimal amount,LocalDateTime transactionDate,String category) {}
    private record PdfParts(List<String> encoded,boolean omitted) {}

    // Process existing notice IDs in small pages, never modify the Gmail checkpoint.
    public ScanPage analyze(String owner,String token,long after,int limit) {
        if(after<0 || limit<1 || limit>3) throw bad("Invalid scan page");
        var rows=jdbc.query("""
                SELECT n.id,n.source_message_id,d.matched_transaction_id
                FROM investment_notices n LEFT JOIN investment_notice_details d
                   ON d.notice_id=n.id AND d.owner_key=n.owner_key
                WHERE n.owner_key=? AND n.id>? ORDER BY n.id LIMIT ?
                """,(rs,n)->new Notice(rs.getLong(1),rs.getString(2),rs.getObject(3,Long.class)),
                owner,after,limit+1);
        List<ScanItem> result=new ArrayList<>();
        for(Notice row:rows.subList(0,Math.min(limit,rows.size()))) {
            result.add(analyzeNotice(owner,token,row));
        }
        return new ScanPage(result,rows.size()>limit ? rows.get(limit-1).id() : null);
    }

    // Best-effort enrichment of newly captured notices. The scan can retry failures.
    public ScanItem analyzeCapturedNotice(String owner,String token,String messageId) {
        var rows=jdbc.query("""
                SELECT n.id,n.source_message_id,d.matched_transaction_id
                FROM investment_notices n LEFT JOIN investment_notice_details d
                  ON d.notice_id=n.id AND d.owner_key=n.owner_key
                WHERE n.owner_key=? AND n.source_message_id=?
                """,(rs,n)->new Notice(rs.getLong(1),rs.getString(2),rs.getObject(3,Long.class)),
                owner,messageId);
        if(rows.size()!=1) throw new IllegalStateException("Notice not available");
        return analyzeNotice(owner,token,rows.getFirst());
    }

    private ScanItem analyzeNotice(String owner,String token,Notice row) {
        if(row.matched()!=null) return new ScanItem(row.id(),"ALREADY_MATCHED");
        try {
            var email=gmailService.getMessageDetails(token,row.message());
            if(email==null || !row.message().equals(email.id())) throw new IllegalStateException();
            String body=email.body()==null ? "" : email.body();
            boolean bodyOmitted=body.length()>50000;
            if(bodyOmitted) body="";
            PdfParts parts=fetchPdfs(token,row.message());
            JsonNode detail=python.post().uri("/api/v1/extract/investment-details")
                    .contentType(MediaType.APPLICATION_JSON).body(Map.of("body",body,"pdfs",parts.encoded()))
                    .retrieve().body(JsonNode.class);
            if(detail==null) throw new IllegalStateException();
            String status=detail.path("status").asText("");
            if(!Set.of("EXTRACTED","PARTIAL","AMBIGUOUS","NO_DETAILS").contains(status)) throw new IllegalStateException();
            String source=detail.path("source").asText("NONE");
            if(!Set.of("EMAIL_BODY","PDF_ATTACHMENT","MULTIPLE","NONE").contains(source)) throw new IllegalStateException();
            String pdf=detail.path("pdfStatus").asText("NO_PDF");
            if(!Set.of("NO_PDF","PDF_READ","PDF_TOO_LARGE","PDF_UNREADABLE","PDF_ENCRYPTED","PDF_TOO_MANY_PAGES","PDF_NO_TEXT").contains(pdf)) throw new IllegalStateException();
            if(parts.omitted()||bodyOmitted) {pdf="CONTENT_SKIPPED"; if("EXTRACTED".equals(status)) status="PARTIAL";}
            String scheme=detail.path("schemeName").asText(null);
            if(scheme!=null && (scheme.isBlank() || scheme.length()>255 || scheme.contains("@"))) throw new IllegalStateException();
            BigDecimal amount=num(detail,"amount",15,2), nav=num(detail,"nav",24,8), units=num(detail,"units",24,8);
            LocalDate date=detail.path("transactionDate").isTextual() ? LocalDate.parse(detail.path("transactionDate").asText()) : null;
            if(date!=null && (date.isBefore(LocalDate.of(1990,1,1)) || date.isAfter(LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))))) throw new IllegalStateException();
            if("EXTRACTED".equals(status)&&(scheme==null||amount==null||date==null||nav==null||units==null)) throw new IllegalStateException();
            if("AMBIGUOUS".equals(status)||"NO_DETAILS".equals(status)) {scheme=null;amount=null;nav=null;units=null;date=null;}
            int updated=jdbc.update("""
                    INSERT INTO investment_notice_details(notice_id,owner_key,extraction_status,extraction_source,
                           pdf_status,scheme_name,amount,transaction_date,nav,units,checked_at)
                    SELECT id,owner_key,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP
                    FROM investment_notices WHERE id=? AND owner_key=?
                    ON CONFLICT(notice_id) DO UPDATE SET
                       extraction_status=EXCLUDED.extraction_status,extraction_source=EXCLUDED.extraction_source,
                       pdf_status=EXCLUDED.pdf_status,scheme_name=EXCLUDED.scheme_name,amount=EXCLUDED.amount,
                       transaction_date=EXCLUDED.transaction_date,nav=EXCLUDED.nav,units=EXCLUDED.units,checked_at=CURRENT_TIMESTAMP
                    WHERE investment_notice_details.owner_key=EXCLUDED.owner_key
                    AND investment_notice_details.matched_transaction_id IS NULL
                    """,status,source,pdf,scheme,amount,date,nav,units,row.id(),owner);
            return new ScanItem(row.id(),updated==1 ? status : "ALREADY_MATCHED");
        } catch(RuntimeException ex) {
            // Preserve any earlier extraction on transient failure; no raw content or exception body logs.
            return new ScanItem(row.id(),"FAILED");
        }
    }

    private BigDecimal num(JsonNode j,String name,int precision,int scale) {
        if(!j.path(name).isTextual()) return null;
        BigDecimal n=new BigDecimal(j.path(name).asText()).setScale(scale,java.math.RoundingMode.UNNECESSARY);
        if(n.signum()<=0||n.precision()>precision) throw new IllegalStateException();
        return n;
    }

    private PdfParts fetchPdfs(String token,String message) {
        JsonNode raw=gmail.get().uri(u->u.path("/gmail/v1/users/me/messages/{id}").queryParam("format","full").build(message))
                .headers(h->h.setBearerAuth(token)).retrieve().body(JsonNode.class);
        if(raw==null||!message.equals(raw.path("id").asText())) throw new IllegalStateException();
        List<JsonNode> pdfs=new ArrayList<>();
        collect(raw.path("payload"),pdfs,0);
        boolean omitted=pdfs.size()>2;
        List<String> data=new ArrayList<>();
        for(JsonNode part:pdfs.subList(0,Math.min(2,pdfs.size()))) {
            JsonNode body=part.path("body");
            long size=body.path("size").asLong(-1);
            if(size<=0||size>MAX_PDF) {omitted=true;continue;}
            try {
                String encoded=body.path("data").asText("");
                if(encoded.isBlank()) {
                    String attachment=body.path("attachmentId").asText("");
                    if(attachment.isBlank()) {omitted=true;continue;}
                    JsonNode response=gmail.get().uri(u->u.path("/gmail/v1/users/me/messages/{message}/attachments/{attachment}")
                            .build(message,attachment)).headers(h->h.setBearerAuth(token)).retrieve().body(JsonNode.class);
                    if(response==null||response.path("size").asLong(-1)>MAX_PDF) {omitted=true;continue;}
                    encoded=response.path("data").asText("");
                }
                if(encoded.isBlank()||encoded.length()>2_666_684) {omitted=true;continue;}
                data.add(encoded);
            } catch(RuntimeException ex) { omitted=true; }
        }
        return new PdfParts(data,omitted);
    }
    private void collect(JsonNode part,List<JsonNode> out,int depth) {
        if(depth>20||out.size()>20) return;
        // Never follow attached/forwarded email messages.
        if("message/rfc822".equalsIgnoreCase(part.path("mimeType").asText())) return;
        String name=part.path("filename").asText("").toLowerCase(java.util.Locale.ROOT);
        if("application/pdf".equalsIgnoreCase(part.path("mimeType").asText())||name.endsWith(".pdf")) {out.add(part);return;}
        for(JsonNode child:part.path("parts")) collect(child,out,depth+1);
    }

    public List<Detail> list(String owner,String month) {
        YearMonth m;
        try {m=YearMonth.parse(month);} catch(RuntimeException ex) {throw bad("Invalid report month");}
        return jdbc.query("""
                SELECT n.id,n.institution,n.notice_type,n.received_at,
                       d.extraction_status,d.extraction_source,d.pdf_status,d.scheme_name,d.amount,
                       d.transaction_date,d.nav,d.units,d.matched_transaction_id
                FROM investment_notices n LEFT JOIN investment_notice_details d
                  ON d.notice_id=n.id AND d.owner_key=n.owner_key
                WHERE n.owner_key=?
                  AND COALESCE(d.transaction_date,(n.received_at AT TIME ZONE 'Asia/Kolkata')::date)>=?
                  AND COALESCE(d.transaction_date,(n.received_at AT TIME ZONE 'Asia/Kolkata')::date)<?
                ORDER BY COALESCE(d.transaction_date,(n.received_at AT TIME ZONE 'Asia/Kolkata')::date) DESC,n.id DESC
                LIMIT 200
                """,(rs,n)->new Detail(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getObject(4,OffsetDateTime.class),
                        rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getBigDecimal(9),
                        rs.getObject(10,LocalDate.class),rs.getBigDecimal(11),rs.getBigDecimal(12),rs.getObject(13,Long.class)),
                owner,m.atDay(1),m.plusMonths(1).atDay(1));
    }

    // Candidate suggestions are not a claim of bank settlement and do not write anything.
    public List<Match> candidates(String owner,long noticeId) {
        return jdbc.query("""
                SELECT t.id,t.merchant,t.amount,t.transaction_date,t.category
                FROM investment_notice_details d
                JOIN investment_notices n ON n.id=d.notice_id AND n.owner_key=d.owner_key
                JOIN transactions t ON t.owner_key=d.owner_key AND t.amount=d.amount
                WHERE d.owner_key=? AND d.notice_id=? AND d.extraction_status='EXTRACTED'
                  AND d.matched_transaction_id IS NULL AND n.notice_type IN ('SIP','PURCHASE')
                  AND t.synthetic=false AND t.source IN ('GMAIL','SMS','PDF') AND t.transaction_type='DEBIT'
                  AND t.payment_method IN ('UPI','BANK_TRANSFER')
                  AND t.transaction_date>=d.transaction_date-2
                  AND t.transaction_date<d.transaction_date+3
                  AND COALESCE(t.category,'') NOT IN ('TRANSFER','SELF_TRANSFER','INVESTMENT_REDEMPTION')
                  AND NOT EXISTS (SELECT 1 FROM investment_notice_details x WHERE x.matched_transaction_id=t.id)
                ORDER BY t.transaction_date,t.id LIMIT 20
                """,(rs,n)->new Match(rs.getLong(1),rs.getString(2),rs.getBigDecimal(3),
                rs.getObject(4,LocalDateTime.class),rs.getString(5)),owner,noticeId);
    }

    @Transactional
    public boolean reconcile(String owner,long noticeId,long transactionId) {
        preferences.lockOwner(owner);
        // Lock the detail row before rechecking the candidates; a concurrent extraction cannot replace its amount/date.
        var locked=jdbc.query("""
                SELECT matched_transaction_id FROM investment_notice_details
                WHERE owner_key=? AND notice_id=? FOR UPDATE
                """,(rs,n)->new Notice(noticeId,"",rs.getObject(1,Long.class)),owner,noticeId);
        if(locked.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Investment detail not found");
        if(locked.getFirst().matched()!=null) {
            if(locked.getFirst().matched()==transactionId)return true;
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Investment is already matched");
        }
        // Lock the selected confirmed row, then evaluate eligibility again.
        var confirmed=jdbc.query("""
                SELECT id FROM transactions WHERE id=? AND owner_key=? AND synthetic=false FOR UPDATE
                """,(rs,n)->rs.getLong(1),transactionId,owner);
        if(confirmed.isEmpty()||candidates(owner,noticeId).stream().noneMatch(x->x.id()==transactionId))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Debit no longer matches; refresh and try again");
        int updated=jdbc.update("UPDATE transactions SET category='INVESTMENT_PURCHASE',version=version+1 WHERE id=? AND owner_key=?",transactionId,owner);
        if(updated!=1) throw new IllegalStateException();
        jdbc.update("""
                UPDATE pending_transactions SET category='INVESTMENT_PURCHASE',version=COALESCE(version,0)+1
                WHERE owner_key=? AND approved_transaction_id=? AND status='APPROVED' AND synthetic=false
                """,owner,transactionId);
        jdbc.update("""
                UPDATE investment_notice_details SET matched_transaction_id=?
                WHERE owner_key=? AND notice_id=? AND matched_transaction_id IS NULL
                """,transactionId,owner,noticeId);
        return true;
    }
    private ResponseStatusException bad(String message) {return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);}
}
