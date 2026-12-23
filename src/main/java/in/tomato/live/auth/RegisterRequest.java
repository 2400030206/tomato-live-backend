package in.tomato.live.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import in.tomato.live.rider.Coordinates;
import jakarta.validation.Valid;
import in.tomato.live.account.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank @Size(max = 100) String name,
        @NotBlank @Email @Size(max = 254) String email,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        @NotBlank @Size(min = 8, max = 72) String password,
        @NotNull Role role,
        @Valid Coordinates pickup) {
}
