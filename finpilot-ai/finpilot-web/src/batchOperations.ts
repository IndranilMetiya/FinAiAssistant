// Process bounded, sequential requests. Keep the existing server-side checks.
// A stop request takes effect after the in-flight request has finished.
export type Cursor = number | string | null;
export type PageDecision<C extends Cursor> =
  | { kind: "next"; cursor: C }
  | { kind: "done" }
  | { kind: "retry"; message: string }
  | { kind: "pause"; message: string };

export type BatchOutcome = { kind: "complete" | "stopped" | "paused"; message: string; requests: number };

export function nextPage<C extends Cursor>(cursor: C | null | undefined): PageDecision<C> {
  return cursor === null || cursor === undefined || cursor === ""
    ? {kind:"done"} : {kind:"next",cursor};
}

export async function runPages<C extends Cursor,P>(options: {
  start: C;
  request: (cursor:C)=>Promise<P>;
  decide: (page:P)=>PageDecision<C>;
  onPage: (page:P)=>void;
  onCursor: (cursor:C|null)=>void;
  shouldStop: ()=>boolean;
  maxRequests?: number;
  retryDelayMs?: number;
}):Promise<BatchOutcome> {
  const {request,decide,onPage,onCursor,shouldStop}=options;
  const seen=new Set<Cursor>([options.start]);
  let cursor=options.start, requests=0, retries=0;
  const max=options.maxRequests??500;
  const outcome=(kind:BatchOutcome["kind"],message:string):BatchOutcome=>({kind,message,requests});

  while(requests<max) {
    if(shouldStop())return outcome("stopped","Stopped. Continue to resume from the next unprocessed page.");
    const page=await request(cursor);
    requests++;
    const decision=decide(page);
    onPage(page);
    if(decision.kind==="done") {
      onCursor(null);
      return outcome("complete","Scan complete.");
    }
    if(decision.kind==="pause")return outcome("paused",decision.message);
    if(decision.kind==="retry") {
      // The server intentionally keeps the same cursor on a partially failed page.
      // Retry that page once; imports are already deduplicated by Gmail message ID.
      if(shouldStop())return outcome("stopped","Stopped. The incomplete page can be retried.");
      if(retries>=1)return outcome("paused",decision.message);
      retries++;
      const delay=options.retryDelayMs??750;
      if(delay>0)await new Promise<void>(resolve=>setTimeout(resolve,delay));
      continue;
    }
    if(decision.cursor===null||decision.cursor===""||seen.has(decision.cursor)
       ||(typeof cursor==="number"&&typeof decision.cursor==="number"&&decision.cursor<=cursor)) {
      return outcome("paused","The server returned a repeated or invalid page cursor. Restart the scan if needed.");
    }
    cursor=decision.cursor;
    seen.add(cursor); retries=0; onCursor(cursor);
  }
  return outcome("paused","Safety limit reached. Continue to process the remaining pages.");
}

export type ApprovalAttempt =
  | {kind:"approved"}
  | {kind:"skipped"|"failed"|"auth"; message:string};
export type ApprovalProgress = {total:number;processed:number;approved:number;skipped:number;failed:number};
export type ApprovalBatchResult = ApprovalProgress & {remaining:number;stopped:boolean;authExpired:boolean;haltMessage:string};

// The attempt callback must use the existing individual approval endpoint, never
// a direct ledger mutation. Conflicts skip that snapshot; uncertain writes stop
// the batch so the client can refresh before attempting any more approvals.
export async function runApprovalBatch<T>(options:{
  items:readonly T[];
  attempt:(item:T)=>Promise<ApprovalAttempt>;
  shouldStop:()=>boolean;
  onResult:(item:T,outcome:ApprovalAttempt,progress:ApprovalProgress)=>void;
}):Promise<ApprovalBatchResult> {
  const progress:ApprovalProgress={total:options.items.length,processed:0,approved:0,skipped:0,failed:0};
  let authExpired=false,haltMessage="";
  for(const item of options.items){
    if(options.shouldStop())break;
    const outcome=await options.attempt(item);
    progress.processed++;
    if(outcome.kind==="approved")progress.approved++;
    else if(outcome.kind==="skipped")progress.skipped++;
    else {
      progress.failed++;
      haltMessage=outcome.message;authExpired=outcome.kind==="auth";
    }
    options.onResult(item,outcome,{...progress});
    if(outcome.kind==="failed"||outcome.kind==="auth")break;
  }
  return {...progress,remaining:progress.total-progress.processed,
    stopped:options.shouldStop()&&progress.processed<progress.total,
    authExpired,haltMessage};
}
