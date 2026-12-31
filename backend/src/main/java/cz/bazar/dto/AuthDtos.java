package cz.bazar.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** DTO přihlášení, registrace a tokenů. */
public class AuthDtos {

  public record RegisterRequest(
      @Email @NotBlank @Size(max = 254) String email,
      @Size(min = 8, max = 128) @NotBlank String password,
      @Size(min = 1, max = 100) @NotBlank String displayName,
      @Pattern(regexp = "private|trader") @NotBlank String sellerType) {}

  public record LoginRequest(@Email @NotBlank String email, @NotBlank String password) {}

  public record AuthResponse(Long id, String token, String refreshToken) {}

  /** Token může chybět v těle — web ho posílá httpOnly cookie (viz AuthController). */
  public record RefreshRequest(@Size(max = 4096) String refreshToken) {}

  public record ChangePasswordRequest(
      @NotBlank @Size(max = 128) String currentPassword,
      @NotBlank @Size(min = 8, max = 128) String newPassword) {}
}
