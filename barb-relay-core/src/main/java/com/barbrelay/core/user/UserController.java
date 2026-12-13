package com.barbrelay.core.user;

import com.barbrelay.core.common.ApiPaths;
import org.springframework.http.HttpHeaders;
import com.barbrelay.core.auth.AuthService;
import com.barbrelay.core.auth.JwtCookies;
import com.barbrelay.core.auth.JwtUser;
import com.barbrelay.core.common.dto.UpdateName;
import com.barbrelay.core.user.dto.ChangePassword;
import com.barbrelay.core.user.dto.Signup;
import com.barbrelay.core.user.dto.UserResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(ApiPaths.API_V1_USERS)
public class UserController {
    private final UserService service;
    private final AuthService auth;
    private final JwtCookies cookies;

    public UserController(UserService service,
            AuthService auth, JwtCookies cookies) {
        this.service = service;
        this.auth = auth;
        this.cookies = cookies;
    }

    @PostMapping("")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse register(@Valid @RequestBody Signup request, HttpServletRequest http,
            HttpServletResponse response) {
        var user_response = service.registerUser(request);
        var result = auth.login(request.email(), request.password(), http.getRemoteAddr());
        var principal = result.user();
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if (principal != null)
            cookies.issue(result.refresh(), http, response);
        return user_response;
    }

    @GetMapping(ApiPaths.USER_ID)
    public UserResponse get(@PathVariable("userId") UUID user_id) {
        return service.getUser(user_id);
    }

    @PutMapping(ApiPaths.USER_ID)
    public UserResponse update(@PathVariable("userId") UUID user_id, @Valid @RequestBody UpdateName request) {
        return service.updateUser(user_id, request);
    }

    @PutMapping(ApiPaths.USER_ID_PASSWORD)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(@PathVariable("userId") UUID user_id, @Valid @RequestBody ChangePassword request,
            HttpServletRequest http, HttpServletResponse response) {
        service.changePassword(user_id, request);
        cookies.clear(http, response);
    }

    @DeleteMapping(ApiPaths.USER_ID)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("userId") UUID user_id, HttpServletRequest http,
            HttpServletResponse response) {
        service.deleteUser(user_id);
        if (user_id.equals(JwtUser.current().id()))
            cookies.clear(http, response);
    }
}
