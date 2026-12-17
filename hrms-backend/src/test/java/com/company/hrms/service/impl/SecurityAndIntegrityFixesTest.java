package com.company.hrms.service.impl;

import com.company.hrms.config.SecurityConfig;
import com.company.hrms.controller.DatabaseTestController;
import com.company.hrms.controller.DatabaseTestController.RoleResponse;
import com.company.hrms.controller.EmployeeController;
import com.company.hrms.controller.HolidayController;
import com.company.hrms.dto.response.HolidayDto;
import com.company.hrms.entity.*;
import com.company.hrms.repository.*;
import com.company.hrms.security.JwtAuthenticationFilter;
import com.company.hrms.service.SessionHelperService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("HRMS Security & Integrity Fixes Unit Test Suite")
public class SecurityAndIntegrityFixesTest {

    @Mock
    private UserSessionRepository userSessionRepository;

    @Mock
    private EmployeeRepository employeeRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private AttendanceRepository attendanceRepository;

    @Mock
    private LeaveBalanceRepository leaveBalanceRepository;

    @Mock
    private LeaveRepository leaveRepository;

    @Mock
    private SessionHelperService sessionHelperService;

    @InjectMocks
    private SessionHelperService sessionHelperServiceInstance;

    @InjectMocks
    private EmployeeServiceImpl employeeService;

    @InjectMocks
    private LeaveServiceImpl leaveService;

    @InjectMocks
    private AttendanceServiceImpl attendanceService;

    @Test
    @DisplayName("BAL-002: Verify month-wise leave day distribution logic excluding weekends")
    void testMapLeaveDaysByMonth() {
        // Aug 28, 2026 (Friday) to Sep 2, 2026 (Wednesday)
        // Weekdays: Aug 28 (Fri), Aug 31 (Mon), Sep 1 (Tue), Sep 2 (Wed) -> Total 4 weekdays.
        // Aug portion: 2/4 = 0.5. Sep portion: 2/4 = 0.5.
        LocalDate start = LocalDate.of(2026, 8, 28);
        LocalDate end = LocalDate.of(2026, 9, 2);
        
        Map<YearMonth, Double> dist = leaveService.mapLeaveDaysByMonth(start, end, 4.0);
        
        assertEquals(2, dist.size());
        assertEquals(2.0, dist.get(YearMonth.of(2026, 8)));
        assertEquals(2.0, dist.get(YearMonth.of(2026, 9)));
    }

    @Test
    @DisplayName("BAL-002: Verify month-wise leaf distribution for same month leaves")
    void testMapLeaveDaysSameMonth() {
        LocalDate start = LocalDate.of(2026, 8, 3);
        LocalDate end = LocalDate.of(2026, 8, 7); // 5 weekdays
        
        Map<YearMonth, Double> dist = leaveService.mapLeaveDaysByMonth(start, end, 5.0);
        
        assertEquals(1, dist.size());
        assertEquals(5.0, dist.get(YearMonth.of(2026, 8)));
    }

    @Test
    @DisplayName("AUTH-005: Verify SessionHelperService revokes user sessions in REQUIRES_NEW propagation")
    void testRevokeAllUserSessionsPropagation() {
        LocalDateTime now = LocalDateTime.now();
        sessionHelperServiceInstance.revokeAllUserSessions(123L, now);
        verify(userSessionRepository, times(1)).revokeAllUserSessions(123L, now);
    }

    @Test
    @DisplayName("AUTH-003: Verify soft-delete deactivates linked User and revokes active sessions")
    void testSoftDeleteEmployeeUserDeactivation() {
        Employee employee = new Employee();
        employee.setId(1L);
        employee.setActive(true);
        
        User user = new User();
        user.setId(10L);
        user.setActive(true);
        employee.setUser(user);

        when(employeeRepository.findById(1L)).thenReturn(Optional.of(employee));

        employeeService.deleteEmployee(1L);

        assertFalse(employee.getActive());
        assertFalse(user.getActive());
        verify(userRepository, times(1)).save(user);
        verify(sessionHelperService, times(1)).revokeAllUserSessions(eq(10L), any(LocalDateTime.class));
    }

    @Test
    @DisplayName("HOL-001: Verify POST /api/v1/holidays/clear-cache restricts access to ADMIN/HR only")
    void testHolidayCacheClearPreAuthorize() throws Exception {
        Method method = HolidayController.class.getMethod("clearCacheAndRefresh");
        assertTrue(method.isAnnotationPresent(PreAuthorize.class));
        PreAuthorize annotation = method.getAnnotation(PreAuthorize.class);
        assertEquals("hasAnyRole('ADMIN', 'HR')", annotation.value());
    }

    @Test
    @DisplayName("SEC-005: Verify GET /api/v1/test/roles restricts access to ADMIN only")
    void testTestRolesPreAuthorize() throws Exception {
        Method method = DatabaseTestController.class.getMethod("getRoles");
        assertTrue(method.isAnnotationPresent(PreAuthorize.class));
        PreAuthorize annotation = method.getAnnotation(PreAuthorize.class);
        assertEquals("hasRole('ADMIN')", annotation.value());
    }

    @Test
    @DisplayName("SEC-006: Verify the employee directory is not available to a basic employee")
    void testEmployeeDirectoryRequiresManagementAuthority() throws Exception {
        Method method = EmployeeController.class.getMethod(
                "getAllEmployees", int.class, int.class, String.class, String.class,
                String.class, String.class, String.class);
        PreAuthorize annotation = method.getAnnotation(PreAuthorize.class);

        assertNotNull(annotation);
        assertEquals(
                "hasAnyAuthority('ROLE_ADMIN', 'ADMIN', 'ROLE_HR', 'HR', 'ROLE_MANAGER', 'MANAGER', 'EMPLOYEE_MANAGEMENT_VIEW')",
                annotation.value());
    }

    @Test
    @DisplayName("ATT-004: Verify biometric clock-in rejects missing employee profile setup")
    void testClockInRejectsMissingProfile() {
        User user = new User();
        user.setId(99L);
        user.setEmail("phantom@company.com");

        when(userRepository.findByEmail("phantom@company.com")).thenReturn(Optional.of(user));
        when(employeeRepository.findByUserId(99L)).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class, () -> {
            // Under test, clockIn calls getOrCreateEmployee which should throw
            attendanceService.clockIn("phantom@company.com", null);
        });
    }
}
