package com.company.hrms.controller;

import java.time.LocalDate;
import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.company.hrms.dto.response.DashboardSummaryDto;
import com.company.hrms.dto.response.HolidayDto;
import com.company.hrms.entity.Attendance;
import com.company.hrms.entity.AttendanceStatus;
import com.company.hrms.entity.Leave;
import com.company.hrms.repository.AttendanceRepository;
import com.company.hrms.repository.EmployeeRepository;
import com.company.hrms.repository.LeaveRepository;
import com.company.hrms.service.Google_Calendar_Service.GoogleCalendarService;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final EmployeeRepository employeeRepository;
    private final AttendanceRepository attendanceRepository;
    private final LeaveRepository leaveRepository;
    private final GoogleCalendarService googleCalendarService;

    @GetMapping("/summary")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'ADMIN', 'ROLE_HR', 'HR', 'ROLE_MANAGER', 'MANAGER', 'EMPLOYEE_MANAGEMENT_VIEW')")
    public ResponseEntity<DashboardSummaryDto> getSummary() {
        long totalEmp = employeeRepository.countByActiveTrue();

        LocalDate today = LocalDate.now();
        long presentCount = attendanceRepository.countPresentEmployeesByDate(today);

        long effectiveTotal = totalEmp > 0 ? totalEmp : 1;
        double rate = (double) presentCount / effectiveTotal * 100.0;
        double roundedRate = Math.round(rate * 10.0) / 10.0;

        long realPendingLeaves = leaveRepository.countByStatus(Leave.LeaveStatus.PENDING);

        long upcomingHolidays = 0;
        try {
            List<HolidayDto> holidays = googleCalendarService.getPublicHolidays();
            if (holidays != null) {
                upcomingHolidays = holidays.stream()
                        .filter(h -> h.getDate() != null)
                        .map(h -> LocalDate.parse(h.getDate()))
                        .filter(d -> !d.isBefore(today))
                        .count();
            }
        } catch (Exception e) {
            // Fallback to 0 if API/cache call fails
        }

        DashboardSummaryDto summary = DashboardSummaryDto.builder()
                .totalEmployees(totalEmp)
                .presentToday(presentCount)
                .absentToday(Math.max(0, totalEmp - presentCount))
                .attendanceRate(roundedRate)
                .pendingLeaves(realPendingLeaves)
                .activeProjects(0) // Project domain is not implemented
                .upcomingHolidays(upcomingHolidays)
                .build();

        return ResponseEntity.ok(summary);
    }
}
