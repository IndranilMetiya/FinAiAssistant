package com.finagent.backend.controller;

import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.HtmlUtils;

@Profile("local")
@RestController
@RequestMapping("/api/v1/admin/test")
public class AdminTestController {

    @GetMapping(
            value = "/grants",
            produces = MediaType.TEXT_HTML_VALUE
    )
    public ResponseEntity<String> grantForm(CsrfToken csrfToken) {

        String parameterName = HtmlUtils.htmlEscape(
                csrfToken.getParameterName()
        );

        String token = HtmlUtils.htmlEscape(
                csrfToken.getToken()
        );

        String html = """
                <!DOCTYPE html>
                <html>
                <head>
                    <title>FinPilot Admin Testing</title>
                </head>
                <body>

                    <h1>FinPilot Membership Management</h1>

                    <h2>Grant Access</h2>

                    <form method="post"
                          action="/api/v1/admin/feature-grants">

                        <input type="hidden"
                               name="%s"
                               value="%s">

                        <label>User ID:</label>
                        <input type="number"
                               name="userId"
                               value="1"
                               min="1"
                               required>

                        <br><br>

                        <label>Membership:</label>
                        <select name="grantType">
                            <option value="TESTER">Tester</option>
                            <option value="PRO">Pro</option>
                        </select>

                        <br><br>

                        <label>Duration in days:</label>
                        <input type="number"
                               name="durationDays"
                               value="90"
                               min="1"
                               max="365"
                               required>

                        <br><br>

                        <button type="submit">Grant Access</button>

                    </form>

                    <hr>

                    <h2>Revoke Access</h2>

                    <form method="post"
                          action="/api/v1/admin/feature-grants/revoke">

                        <input type="hidden"
                               name="%s"
                               value="%s">

                        <label>User ID:</label>
                        <input type="number"
                               name="userId"
                               value="1"
                               min="1"
                               required>

                        <button type="submit">Revoke Access</button>

                    </form>

                </body>
                </html>
                """.formatted(
                parameterName,
                token,
                parameterName,
                token
        );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_HTML)
                .body(html);
    }

    @GetMapping(
            value = "/platform-access",
            produces = MediaType.TEXT_HTML_VALUE
    )
    public ResponseEntity<String> platformAccessForm(
            CsrfToken csrfToken) {

        String html = """
            <!DOCTYPE html>
            <html>
            <head>
                <title>FinPilot Platform Settings</title>
            </head>
            <body>

                <h1>FinPilot Platform Settings</h1>

                <form method="post"
                      action="/api/v1/admin/platform-access">

                    <input type="hidden"
                           name="%s"
                           value="%s">

                    <label>Platform Access:</label>

                    <select name="accessMode">

                        <option value="OPEN_ACCESS">
                            Free access for everyone
                        </option>

                        <option value="MEMBERSHIP_REQUIRED">
                            Require premium membership
                        </option>

                    </select>

                    <button type="submit">
                        Update Platform Access
                    </button>

                </form>

                <br>

                <a href="/api/v1/admin/platform-access">
                    View Current Configuration
                </a>

            </body>
            </html>
            """.formatted(
                HtmlUtils.htmlEscape(
                        csrfToken.getParameterName()
                ),
                HtmlUtils.htmlEscape(
                        csrfToken.getToken()
                )
        );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_HTML)
                .body(html);
    }
}