package in.tomato.live.auth;

import in.tomato.live.account.Role;

import java.util.UUID;

public record AuthResponse(UUID id, Role role, String token) {
}
