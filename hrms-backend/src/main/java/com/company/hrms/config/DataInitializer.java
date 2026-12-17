package com.company.hrms.config;

import com.company.hrms.entity.Role;
import com.company.hrms.entity.RoleName;
import com.company.hrms.entity.User;
import com.company.hrms.repository.RoleRepository;
import com.company.hrms.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.company.hrms.repository.PermissionRepository;
import java.util.HashSet;

import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class DataInitializer implements CommandLineRunner {

    private final RoleRepository roleRepository;
    private final UserRepository userRepository;
    private final PermissionRepository permissionRepository;
    private final PasswordEncoder passwordEncoder;

    @Value("${app.admin.email:admin@hrms.local}")
    private String adminEmail;

    @Value("${app.admin.password:Admin@12345}")
    private String adminPassword;

    @Override
    @Transactional
    public void run(String... args) {

        Role adminRole = roleRepository
                .findByName(RoleName.ADMIN)
                .orElseThrow(() ->
                        new IllegalStateException(
                                "ADMIN role not found"
                        )
                );

        if (StringUtils.hasText(adminEmail) && StringUtils.hasText(adminPassword)
                && !userRepository.existsByEmail(adminEmail)) {

            User admin = new User();

            admin.setEmail(adminEmail);
            admin.setPassword(
                    passwordEncoder.encode(adminPassword)
            );
            admin.setRole(adminRole);
            admin.setActive(true);

            userRepository.save(admin);

            System.out.println(
                    "Default HRMS admin user created: "
                            + adminEmail
            );
        }

        if (roleRepository.findByName(RoleName.MANAGER).isEmpty()) {
            Role r = new Role();
            r.setName(RoleName.MANAGER);
            roleRepository.save(r);
        }

        if (roleRepository.findByName(RoleName.COORDINATOR).isEmpty()) {
            Role r = new Role();
            r.setName(RoleName.COORDINATOR);
            roleRepository.save(r);
        }

        roleRepository.findByName(RoleName.MANAGER).ifPresent(managerRole -> {
            permissionRepository.findByName("EMPLOYEE_LEAVE_WFH_VIEW").ifPresent(perm -> {
                if (managerRole.getPermissions() == null) {
                    managerRole.setPermissions(new HashSet<>());
                }
                if (!managerRole.getPermissions().contains(perm)) {
                    managerRole.getPermissions().add(perm);
                    roleRepository.save(managerRole);
                }
            });
        });

        roleRepository.findByName(RoleName.COORDINATOR).ifPresent(coordRole -> {
            permissionRepository.findByName("EMPLOYEE_LEAVE_WFH_VIEW").ifPresent(perm -> {
                if (coordRole.getPermissions() == null) {
                    coordRole.setPermissions(new HashSet<>());
                }
                if (!coordRole.getPermissions().contains(perm)) {
                    coordRole.getPermissions().add(perm);
                    roleRepository.save(coordRole);
                }
            });
        });
    }
}
