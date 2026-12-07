package ai.researchworkspace.auth.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.auth.service.AuthService;
import ai.researchworkspace.auth.web.AuthDtos.LoginRequest;
import ai.researchworkspace.auth.web.AuthDtos.LoginResponse;
import ai.researchworkspace.auth.web.AuthDtos.MeResponse;
import ai.researchworkspace.auth.web.AuthDtos.RegisterRequest;
import ai.researchworkspace.auth.web.AuthDtos.RegisterResponse;
import ai.researchworkspace.auth.web.AuthDtos.UpdateMeRequest;
import ai.researchworkspace.user.domain.User;
import ai.researchworkspace.user.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** /api/v1/auth (blueprint Ch.20.3). */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController {
    private final AuthService auth;
    private final UserService users;
    private final SessionManager sessions;

    AuthController(AuthService auth, UserService users, SessionManager sessions) {
        this.auth = auth;
        this.users = users;
        this.sessions = sessions;
    }

    @PostMapping("/register")
    ResponseEntity<RegisterResponse> register(@Valid @RequestBody RegisterRequest body, HttpServletRequest request) {
        User user = auth.register(body.email(), body.password(), body.displayName(), request.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new RegisterResponse(user.id(), user.email(), user.displayName()));
    }

    @PostMapping("/login")
    LoginResponse login(@Valid @RequestBody LoginRequest body, HttpServletRequest request,
                        HttpServletResponse response) {
        AuthenticatedUser user = auth.login(body.email(), body.password(), request.getRemoteAddr());
        String csrf = sessions.establish(user, request, response);
        return new LoginResponse(user.id(), user.displayName(), csrf);
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@AuthenticationPrincipal AuthenticatedUser user, HttpServletRequest request) {
        auth.recordLogout(user);
        sessions.destroy(request);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    MeResponse me(@AuthenticationPrincipal AuthenticatedUser principal, HttpServletRequest request,
                  HttpServletResponse response) {
        return toMe(users.get(principal.id()), sessions.csrfToken(request, response));
    }

    @PatchMapping("/me")
    MeResponse updateMe(@AuthenticationPrincipal AuthenticatedUser principal,
                        @Valid @RequestBody UpdateMeRequest body,
                        HttpServletRequest request, HttpServletResponse response) {
        User updated = users.updateProfile(principal.id(), body.displayName(), body.preferences());
        return toMe(updated, sessions.csrfToken(request, response));
    }

    private static MeResponse toMe(User user, String csrf) {
        return new MeResponse(user.id(), user.email(), user.displayName(), user.platformRole().name(),
                user.preferences(), csrf);
    }
}
