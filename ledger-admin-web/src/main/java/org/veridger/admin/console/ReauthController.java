// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.veridger.admin.console.OwnerReauthService.PasskeyAssertionPayload;
import org.veridger.admin.console.OwnerReauthService.PasskeyChallengeResponse;
import org.veridger.admin.console.OwnerReauthService.ReauthStatusResponse;

/**
 * Owner re-authentication endpoints ({@code /reauth/*}) supporting fresh verification for high-impact operations
 * (passkey assertion, admin token re-entry, and forced OIDC login). Every handler makes one call to
 * {@link OwnerReauthService} with zero branches ({@code ARC-021}).
 */
@Controller
@RequestMapping("/reauth")
public class ReauthController {

    private final OwnerReauthService reauth;

    public ReauthController(OwnerReauthService reauth) {
        this.reauth = reauth;
    }

    @PostMapping(path = "/token", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    ReauthStatusResponse confirmToken(@RequestParam("token") String token, HttpServletRequest request) {
        return reauth.confirmToken(token, request);
    }

    @PostMapping(path = "/passkey/options", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    PasskeyChallengeResponse passkeyOptions(HttpServletRequest request) {
        return reauth.passkeyOptions(request);
    }

    @PostMapping(path = "/passkey/verify", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    ReauthStatusResponse verifyPasskey(@RequestBody PasskeyAssertionPayload payload, HttpServletRequest request) {
        return reauth.verifyPasskey(payload, request);
    }

    @GetMapping("/oidc")
    String startOidc(@RequestParam(name = "returnTo", required = false) String returnTo, HttpServletRequest request) {
        return reauth.startOidcRedirect(returnTo, request);
    }
}
