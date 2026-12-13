package com.barbrelay.core.workspace;

import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.core.auth.JwtCookies;
import com.barbrelay.core.auth.JwtUser;
import com.barbrelay.core.auth.access.WorkspaceAccess;
import com.barbrelay.core.user.dto.UserResponse;
import com.barbrelay.core.workspace.dto.AccountUpdate;
import com.barbrelay.core.workspace.dto.ClientUser;
import com.barbrelay.core.workspace.dto.ResetPassword;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(ApiPaths.API_V1_CLIENTS)
public class ClientController {
    private final ClientService service;private final WorkspaceAccess access;private final AuditLogs audit;private final JwtCookies cookies;
    public ClientController(ClientService service,WorkspaceAccess access,AuditLogs audit,JwtCookies cookies) {this.service=service;this.access=access;this.audit=audit;this.cookies=cookies;}
    @GetMapping(ApiPaths.CLIENT_ID) public Map<String,Object> get(@PathVariable("clientId") UUID client_id) { return service.get(client_id); }
    @PostMapping(ApiPaths.CLIENT_ID_USERS) @ResponseStatus(HttpStatus.CREATED)
    public UserResponse createUser(@PathVariable("clientId") UUID client_id,@Valid @RequestBody ClientUser request) {return service.createUser(client_id,request);}
    @GetMapping(ApiPaths.CLIENT_ID_USERS) public ClientService.UserList users(@PathVariable("clientId") UUID client_id,@RequestParam(name = "q", defaultValue="") String searchQuery,@RequestParam(defaultValue="") String role,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {return service.users(client_id,searchQuery,role,page,size);}
    @PutMapping(ApiPaths.CLIENT_ID_USERS_USER_ID) @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable("clientId") UUID client_id,@PathVariable("userId") UUID user_id,@Valid @RequestBody AccountUpdate request) { service.updateAccount(client_id,user_id,request); }
    @PutMapping(ApiPaths.CLIENT_ID_USERS_USER_ID_PASSWORD) @ResponseStatus(HttpStatus.NO_CONTENT)
    public void password(@PathVariable("clientId") UUID client_id,@PathVariable("userId") UUID user_id,@Valid @RequestBody ResetPassword request,HttpServletRequest http,HttpServletResponse response) {
        service.resetPassword(client_id,user_id,request.newPassword());
        if(JwtUser.current().id().equals(user_id)) cookies.clear(http,response);
    }
    @DeleteMapping(ApiPaths.CLIENT_ID_USERS_USER_ID) @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable("clientId") UUID client_id,@PathVariable("userId") UUID user_id,HttpServletRequest http,HttpServletResponse response) {service.removeUser(client_id,user_id);if(JwtUser.current().id().equals(user_id))cookies.clear(http,response);}
    @GetMapping(ApiPaths.CLIENT_ID_AUDIT_LOGS)
    public Map<String,Object> logs(@PathVariable("clientId") UUID client_id,@RequestParam(defaultValue="") String resources,@RequestParam(defaultValue="") String actions,@RequestParam(defaultValue="") String actors,@RequestParam(defaultValue="") String scopes,@RequestParam(defaultValue="desc") String sort,@RequestParam(name = "q", defaultValue="") String searchQuery,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        access.clientAdmin(client_id);return audit.listClient(client_id,resources,actions,actors,scopes,sort,searchQuery,page,size);
    }
}
