package com.ecom.security;

import com.ecom.dto.UserPrincipal;
import com.ecom.entity.UserEntity;
import com.ecom.enums.UserRole;
import com.ecom.repository.UserRepository;
import org.springframework.core.convert.converter.Converter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Collection;

@Component
public class ChoreoUserConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final UserRepository users;

    public ChoreoUserConverter(UserRepository users) {
        this.users = users;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        // 1. Read the role from the token
        UserRole role = hasRole(jwt, "ADMIN") ? UserRole.ADMIN : UserRole.CUSTOMER;

        // 2. Find this person in our database, or create them
        UserEntity user = findOrCreate(jwt);

        // 3. Choreo owns the role, so keep our copy the same
        if (user.getRole() != role) {
            user.setRole(role);
            user = users.save(user);
        }

        // 4. Give Spring Security our own user object
        UserPrincipal principal = UserPrincipal.fromToken(user.getId(), user.getEmail(), role);
        return new UsernamePasswordAuthenticationToken(principal, jwt, principal.getAuthorities());
    }

    // "roles" can arrive as a list or as text like "ADMIN,OTHER"
    private static boolean hasRole(Jwt jwt, String wanted) {
        Object roles = jwt.getClaims().get("roles");
        if (roles instanceof Collection<?> list) {
            return list.contains(wanted);
        }
        return roles instanceof String text
                && Arrays.stream(text.split(",")).map(String::trim).anyMatch(wanted::equals);
    }

    private UserEntity findOrCreate(Jwt jwt) {
        String subject = jwt.getSubject();   // the user's permanent id at Choreo
        if (subject == null) {
            throw new BadCredentialsException("The token has no subject");
        }

        // Returning user
        UserEntity user = users.findByIdpSubject(subject);
        if (user != null) {
            return user;
        }

        String email = jwt.getClaimAsString("email");
        if (email == null) {
            throw new BadCredentialsException("The token has no email");
        }

        user = users.findByEmail(email);
        if (user == null) {
            // Brand new customer
            user = new UserEntity();
            user.setEmail(email);
            user.setFirstName(jwt.getClaimAsString("given_name"));
            user.setLastName(jwt.getClaimAsString("family_name"));
        } else if (user.getIdpSubject() != null
                || !Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified"))) {
            // The email already has an account, and this person hasn't proved it's theirs
            throw new BadCredentialsException("This email already has an account");
        }
        user.setIdpSubject(subject);

        try {
            return users.save(user);
        } catch (DataIntegrityViolationException e) {
            // Two first requests arrived together, and the other one saved the user first
            UserEntity created = users.findByIdpSubject(subject);
            if (created == null) {
                throw e;
            }
            return created;
        }
    }
}
