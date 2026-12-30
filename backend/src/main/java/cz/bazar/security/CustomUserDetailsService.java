package cz.bazar.security;

import cz.bazar.domain.User;
import cz.bazar.repository.UserRepository;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.authentication.DisabledException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class CustomUserDetailsService implements UserDetailsService {
  private final UserRepository users;
  private final cz.bazar.service.EmailCryptoService emails;

  public CustomUserDetailsService(UserRepository users, cz.bazar.service.EmailCryptoService emails) {
    this.users = users;
    this.emails = emails;
  }

  @Override
  public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
    User u = users.findByEmailBidxIn(emails.blindCandidates(email)).stream().findFirst()
        .orElseThrow(() -> new UsernameNotFoundException("Uživatel nenalezen."));
    // Blokovaný účet se nepřihlásí; je to jiný stav než GDPR soft-delete.
    if (u.isBlocked()) throw new DisabledException("Účet byl zablokován administrátorem.");
    List<SimpleGrantedAuthority> auth = new ArrayList<>();
    auth.add(new SimpleGrantedAuthority("ROLE_USER"));
    if (u.getRoles() != null) {
      u.getRoles().forEach(r -> auth.add(new SimpleGrantedAuthority("ROLE_" + r)));
    }
    return new org.springframework.security.core.userdetails.User(email, u.getPasswordHash(), auth);
  }
}
