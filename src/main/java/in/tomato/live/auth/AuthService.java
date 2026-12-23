package in.tomato.live.auth;

import in.tomato.live.account.RiderProfile;
import in.tomato.live.account.RiderProfileRepository;
import in.tomato.live.account.Role;
import in.tomato.live.account.UserAccount;
import in.tomato.live.account.UserAccountRepository;
import in.tomato.live.security.TokenService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

@Service
public class AuthService {
    private final UserAccountRepository accounts;
    private final RiderProfileRepository riders;
    private final PasswordEncoder passwords;
    private final TokenService tokens;
    private final String dummyHash;

    public AuthService(UserAccountRepository accounts, RiderProfileRepository riders,
                       PasswordEncoder passwords, TokenService tokens) {
        this.accounts = accounts;
        this.riders = riders;
        this.passwords = passwords;
        this.tokens = tokens;
        // Unknown emails still take one password check.
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        if (request.role() == Role.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin registration is disabled");
        }
        checkPasswordLength(request.password());
        UserAccount account = new UserAccount(request.name().strip(), normalize(request.email()),
                passwords.encode(request.password()), request.role());
        if (request.pickup() != null) {
            if (request.role() != Role.RESTAURANT) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pickup requires a restaurant");
            }
            account.setPickup(request.pickup().lat(), request.pickup().lng());
        }
        try {
            accounts.saveAndFlush(account);
        } catch (DataIntegrityViolationException ex) {
            // The unique index arbitrates concurrent requests for the same address.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email already registered", ex);
        }
        if (account.getRole() == Role.RIDER) {
            riders.save(new RiderProfile(account));
        }
        return authenticated(account);
    }

    public AuthResponse login(LoginRequest request) {
        checkPasswordLength(request.password());
        var account = accounts.findByEmail(normalize(request.email()));
        String hash = account.map(UserAccount::getPasswordHash).orElse(dummyHash);
        if (!passwords.matches(request.password(), hash) || account.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
        }
        return authenticated(account.get());
    }

    private AuthResponse authenticated(UserAccount account) {
        return new AuthResponse(account.getId(), account.getRole(), tokens.issue(account));
    }

    private static String normalize(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private static void checkPasswordLength(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password exceeds 72 UTF-8 bytes");
        }
    }
}
