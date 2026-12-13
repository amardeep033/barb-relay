package com.barbrelay.core.auth;

import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.core.common.DomainValues;
import com.barbrelay.core.user.UserService;
import com.barbrelay.core.user.dto.UserResponse;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping(ApiPaths.API_V1_AUTH)
public class AuthController {
    private final AuthService auth;
    private final RefreshTokens refreshTokens;
    private final JwtCookies cookies;
    private final UserService users;
    public AuthController(AuthService auth,JwtCookies cookies,UserService users,RefreshTokens refresh_tokens) {
        this.refreshTokens=refresh_tokens;this.auth=auth;this.cookies=cookies;this.users=users;
    }
    public record Login(@NotBlank @Email @Size(max=320) String email,@NotBlank @Size(max=128) String password) { }
    public record Permissions(boolean manageUsers,boolean createApplications) { }
    public record Me(UserResponse user,String role,Instant expiresAt,Permissions permissions) { }
    @GetMapping(ApiPaths.CSRF) public ResponseEntity<Map<String,String>> csrf(CsrfToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("token",token.getToken(),"headerName",token.getHeaderName()));
    }
    @PostMapping(ApiPaths.LOGIN) public ResponseEntity<?> login(@Valid @RequestBody Login login,HttpServletRequest request,HttpServletResponse response) {
        return signIn(login,request,response);
    }
    private ResponseEntity<?> signIn(Login login,HttpServletRequest request,HttpServletResponse response) {
        var result=auth.login(login.email(),login.password(),request.getRemoteAddr());
        if(result.user()==null) {
            var builder=ResponseEntity.status(result.status());
            if(result.retryAfter()>0) builder.header(HttpHeaders.RETRY_AFTER,Long.toString(result.retryAfter()));
            return builder.body(Map.of("status",result.status(),"detail",result.message()));
        }
        var principal=result.user();
        cookies.issue(result.refresh(),request,response);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(me(principal));
    }
    @PostMapping(ApiPaths.REFRESH) public ResponseEntity<?> refresh(HttpServletRequest request,HttpServletResponse response) {
        var grant=refreshTokens.rotate(cookies.refreshToken(request));
        if(grant==null) {
            cookies.clear(request,response);
            return ResponseEntity.status(401).cacheControl(CacheControl.noStore()).body(Map.of("status",401,"detail","Please sign in again."));
        }
        cookies.issue(grant,request,response);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(me(grant.user()));
    }
    @GetMapping(ApiPaths.ME) public Me me() { return me(JwtUser.current()); }
    private Me me(JwtUser authenticated_user) {
        UserResponse account;
        try { account=users.getUser(authenticated_user.id()); }
        catch(ResponseStatusException missing) {
            if(missing.getStatusCode().value()==404) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Please sign in again.");
            throw missing;
        }
        boolean admin=DomainValues.ADMIN.equals(account.role());
        return new Me(account,account.role(),authenticated_user.expiresAt(),new Permissions(admin,admin));
    }
    @GetMapping(ApiPaths.LOGIN_ATTEMPTS) public List<Map<String,Object>> attempts(@RequestParam(name = "q", defaultValue="") String searchQuery) { return auth.attempts(JwtUser.current().id(),searchQuery); }
    @PostMapping(ApiPaths.LOGOUT) @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(HttpServletRequest request,HttpServletResponse response) {
        // Revoke the refresh family; previously issued access JWTs remain valid until expiry.
        refreshTokens.logout(cookies.refreshToken(request));
        cookies.clear(request,response);
    }
}
