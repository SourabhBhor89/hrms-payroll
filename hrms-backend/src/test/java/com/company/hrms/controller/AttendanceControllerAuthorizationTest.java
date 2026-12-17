package com.company.hrms.controller;

import com.company.hrms.entity.Employee;
import com.company.hrms.entity.User;
import com.company.hrms.repository.AttendanceRegularizationRepository;
import com.company.hrms.repository.AttendanceRepository;
import com.company.hrms.repository.EmployeeRepository;
import com.company.hrms.repository.LeaveRepository;
import com.company.hrms.repository.UserRepository;
import com.company.hrms.service.AttendanceCalculationService;
import com.company.hrms.service.AttendanceService;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AttendanceControllerAuthorizationTest {

    private final AttendanceRepository attendanceRepository = mock(AttendanceRepository.class);
    private final EmployeeRepository employeeRepository = mock(EmployeeRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final AttendanceRegularizationRepository regularizationRepository = mock(AttendanceRegularizationRepository.class);
    private final AttendanceController controller = new AttendanceController(
            attendanceRepository, employeeRepository, userRepository, regularizationRepository,
            mock(AttendanceCalculationService.class), mock(LeaveRepository.class), mock(AttendanceService.class));

    @Test
    void employeeCannotUseEmployeeIdToReadAnotherEmployeesAttendance() {
        User user = new User();
        user.setId(10L);
        user.setActive(true);
        Employee employee = new Employee();
        employee.setId(10L);
        when(userRepository.findByEmailAndActiveTrue("employee@hrms.local")).thenReturn(Optional.of(user));
        when(employeeRepository.findByUserId(10L)).thenReturn(Optional.of(employee));
        when(attendanceRepository.findByEmployeeIdAndDateBetween(eq(10L), any(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        controller.getAttendance(authentication(), 2026, 9, 999L, 0, 10, "date", "desc");

        verify(attendanceRepository).findByEmployeeIdAndDateBetween(eq(10L), any(), any(), any(Pageable.class));
        verify(attendanceRepository, never()).findByEmployeeIdAndDateBetween(eq(999L), any(), any(), any(Pageable.class));
    }

    @Test
    void missingActiveUserDoesNotFallBackToCompanyWideAttendance() {
        when(userRepository.findByEmailAndActiveTrue("employee@hrms.local")).thenReturn(Optional.empty());

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> controller.getAttendance(authentication(), 2026, 9, null, 0, 10, "date", "desc"));

        assertEquals(HttpStatus.UNAUTHORIZED, error.getStatusCode());
        verify(attendanceRepository, never()).findByDateBetween(any(), any(), any(Pageable.class));
    }

    private UsernamePasswordAuthenticationToken authentication() {
        return new UsernamePasswordAuthenticationToken("employee@hrms.local", null,
                List.of(new SimpleGrantedAuthority("ATTENDANCE_VIEW")));
    }
}
