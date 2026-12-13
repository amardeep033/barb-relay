package com.barbrelay.core.auth;

import com.barbrelay.core.common.DomainValues;
import com.barbrelay.core.common.search.ListSearch;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    private final JdbcTemplate db;
    private final PasswordEncoder passwords;
    private final String dummy;
    private final int minutes;
    private final RefreshTokens refreshTokens;
    public AuthService(JdbcTemplate db, PasswordEncoder passwords, @Value("${app.auth.token-minutes:15}") int minutes, RefreshTokens refresh_tokens) {
        this.refreshTokens = refresh_tokens;
        this.db = db; this.passwords = passwords; this.minutes = minutes;
        if (minutes < 1 || minutes > 60) throw new IllegalArgumentException("JWT lifetime must be 1–60 minutes");
        dummy = passwords.encode(UUID.randomUUID().toString());
    }
    public record LoginResult(JwtUser user, int status, String message, long retryAfter, RefreshTokens.Grant refresh) { }
    private record Account(UUID id, String password, String role) { }
    // Return failures instead of throwing, so audit rows and lockouts commit.
    @Transactional
    public LoginResult login(String email, String password, String ip) {
        String normalized = email.strip().toLowerCase(Locale.ROOT), hash = hash(normalized);
        db.update("INSERT INTO barb_relay_core.login_guards(email_hash) VALUES (?) ON CONFLICT DO NOTHING", hash);
        var guard = db.queryForMap("SELECT * FROM barb_relay_core.login_guards WHERE email_hash=? FOR UPDATE", hash);
        Instant now = Instant.now();
        var accounts = db.query("SELECT id,password_hash,role FROM barb_relay_core.users WHERE email=? AND deleted_at IS NULL FOR UPDATE",
                (resultSet,rowNumber) -> new Account(resultSet.getObject("id",UUID.class),resultSet.getString("password_hash"),resultSet.getString("role")), normalized);
        Account account = accounts.isEmpty() ? null : accounts.getFirst();
        Instant locked = instant(guard.get("locked_until"));
        if (locked != null && locked.isAfter(now)) {
            audit(account,hash,ip,DomainValues.LOCKED);
            return new LoginResult(null,429,"Too many login attempts. Try again later.",Math.max(1,Duration.between(now,locked).toSeconds()),null);
        }
        boolean matches = passwords.matches(password, account == null ? dummy : account.password());
        if (account == null || !matches) {
            Instant started = instant(guard.get("window_started_at"));
            int failures = locked != null || started.plusSeconds(900).isBefore(now) ? 1 : ((Number)guard.get("failures")).intValue()+1;
            Instant until = failures >= 5 ? now.plusSeconds(900) : null;
            db.update("UPDATE barb_relay_core.login_guards SET failures=?,window_started_at=?,locked_until=? WHERE email_hash=?",
                    failures,Timestamp.from(failures==1 ? now : started),until==null?null:Timestamp.from(until),hash);
            audit(account,hash,ip,DomainValues.BAD_CREDENTIALS);
            return new LoginResult(null,401,"Email or password is incorrect.",0,null);
        }
        db.update("UPDATE barb_relay_core.login_guards SET failures=0,window_started_at=now(),locked_until=NULL WHERE email_hash=?",hash);
        audit(account,hash,ip,DomainValues.SUCCESS);
        var authenticated_user = new JwtUser(account.id(),account.role(),UUID.randomUUID(),now.plus(Duration.ofMinutes(minutes)));
        return new LoginResult(authenticated_user,200,null,0,refreshTokens.create(authenticated_user));
    }
    public List<Map<String,Object>> attempts(UUID user_id, String searchQuery) {
        return db.queryForList("SELECT attempted_at,(reason='SUCCESS') AS success,reason,ip_address FROM barb_relay_core.login_attempts WHERE user_id=? AND (lower(reason) LIKE ? ESCAPE '!' OR lower(ip_address) LIKE ? ESCAPE '!') ORDER BY attempted_at DESC,id DESC LIMIT 20",user_id,ListSearch.pattern(searchQuery),ListSearch.pattern(searchQuery));
    }
    private void audit(Account user,String hash,String ip,String reason) {
        db.update("INSERT INTO barb_relay_core.login_attempts(id,user_id,email_hash,reason,ip_address) VALUES (?,?,?,?,?)",UUID.randomUUID(),user==null?null:user.id(),hash,reason,ip);
    }
    private static Instant instant(Object value) { return value==null?null:((Timestamp)value).toInstant(); }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
}
