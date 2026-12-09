package com.centralizesys.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public class SecurityUtils {

    private static final Logger log = LoggerFactory.getLogger(SecurityUtils.class);

    private SecurityUtils() {
        // Private constructor
    }

    public static Long getAuthenticatedUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof CustomUserDetails userDetails) {
            return userDetails.getId();
        }
        log.warn("SecurityContext not found or Principal is not CustomUserDetails. Defaulting to System (0).");
        return 0L;
    }

    private static final String DEFAULT_USER_NAME = "Usuario";

    public static String getAuthenticatedUserNombre() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof CustomUserDetails userDetails) {
            if (userDetails.getNombre() != null && !userDetails.getNombre().isBlank()) {
                return userDetails.getNombre();
            }
            if (userDetails.getUsername() != null && !userDetails.getUsername().isBlank()) {
                return userDetails.getUsername();
            }
        }
        return DEFAULT_USER_NAME;
    }

    public static boolean isCurrentUserEmpleado() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getAuthorities() != null) {
            return auth.getAuthorities().stream()
                    .anyMatch(a -> a.getAuthority().equals("ROLE_EMPLEADO"));
        }
        return false;
    }
}
