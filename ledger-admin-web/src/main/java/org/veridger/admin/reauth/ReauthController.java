// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.admin.reauth.ReauthService.PasskeyAssertionBody;
import org.veridger.admin.reauth.ReauthService.PasskeyOptionsBody;
import org.veridger.domain.value.HeaderAddress;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Step-up re-authentication endpoints for sensitive owner actions ({@code /reauth/token},
 * {@code /reauth/passkey/options}, {@code /reauth/passkey/verify}, {@code /reauth/oidc}). Each handler delegates to
 * exactly one {@link ReauthService} method without branching ({@code ARC-021}).
 */
@Controller
@RequiredArgsConstructor
public class ReauthController {

    private final ReauthService reauth;

    @PostMapping("/reauth/token")
    String verifyToken(@RequestParam(name = "token", required = false) String token,
            @RequestParam(name = "returnTo", required = false) String returnTo,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        String target = reauth.verifyToken(token, returnTo, actor, request);
        flash.addFlashAttribute("flashKey", "flash.reauthVerified");
        return "redirect:" + HeaderAddress.ascii(target);
    }

    @PostMapping(path = "/reauth/passkey/options", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    PasskeyOptionsBody passkeyOptions(OwnerIdentity actor, HttpServletRequest request) {
        return reauth.passkeyOptions(actor, request);
    }

    @PostMapping(path = "/reauth/passkey/verify", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    Map<String, Object> verifyPasskey(@RequestBody(required = false) PasskeyAssertionBody body,
            OwnerIdentity actor, HttpServletRequest request) {
        return reauth.verifyPasskey(body, actor, request);
    }

    @GetMapping("/reauth/oidc")
    String beginOidc(@RequestParam(name = "returnTo", required = false) String returnTo,
            OwnerIdentity actor, HttpServletRequest request) {
        return "redirect:" + reauth.beginOidc(returnTo, actor, request);
    }
}
