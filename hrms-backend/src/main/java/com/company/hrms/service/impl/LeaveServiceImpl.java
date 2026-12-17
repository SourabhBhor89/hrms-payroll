package com.company.hrms.service.impl;

import com.company.hrms.dto.request.ApproveLeaveRequest;
import com.company.hrms.dto.request.CreateLeaveRequest;
import com.company.hrms.dto.request.UpdateEmployeeDayStatusRequest;
import com.company.hrms.dto.request.UpdateLeaveRequest;
import com.company.hrms.dto.response.EmployeeLeaveBalanceDetail;
import com.company.hrms.dto.response.EmployeeLeaveDataResponse;
import com.company.hrms.dto.response.LeaveResponse;
import com.company.hrms.dto.response.LeaveTypeResponse;
import com.company.hrms.entity.Attendance;
import com.company.hrms.entity.AttendanceRegularization;
import com.company.hrms.entity.AttendanceStatus;
import com.company.hrms.entity.Employee;
import com.company.hrms.entity.Leave;
import com.company.hrms.entity.LeaveBalance;
import com.company.hrms.entity.LeaveType;
import com.company.hrms.entity.RegularizationStatus;
import com.company.hrms.repository.AttendanceRegularizationRepository;
import com.company.hrms.repository.AttendanceRepository;
import com.company.hrms.repository.EmployeeRepository;
import com.company.hrms.repository.LeaveBalanceRepository;
import com.company.hrms.repository.LeaveRepository;
import com.company.hrms.repository.LeaveTypeRepository;
import com.company.hrms.service.LeaveService;
import com.company.hrms.constants.CacheNames;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.company.hrms.dto.response.EmployeeLeaveWfhSummaryDto;
import com.company.hrms.dto.response.EmployeeSearchResultDto;
import com.company.hrms.dto.response.HolidayDto;
import com.company.hrms.service.Google_Calendar_Service.GoogleCalendarService;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Year;
import java.time.format.TextStyle;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.time.YearMonth;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LeaveServiceImpl implements LeaveService {

    private final LeaveRepository leaveRepository;
    private final LeaveTypeRepository leaveTypeRepository;
    private final LeaveBalanceRepository leaveBalanceRepository;
    private final EmployeeRepository employeeRepository;
    private final AttendanceRepository attendanceRepository;
    private final AttendanceRegularizationRepository regularizationRepository;
    private final GoogleCalendarService googleCalendarService;

    @Override
    @Transactional
    @CacheEvict(value = CacheNames.LEAVES, allEntries = true)
    public LeaveResponse createLeave(CreateLeaveRequest request, Long employeeId) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Employee not found with ID: " + employeeId));

        // Check if leave dates are before joining date
        if (employee.getJoiningDate() != null) {
            if (request.getStartDate().isBefore(employee.getJoiningDate())) {
                throw new IllegalArgumentException("Cannot apply for leave before joining date (" + employee.getJoiningDate() + ")");
            }
            if (request.getEndDate().isBefore(employee.getJoiningDate())) {
                throw new IllegalArgumentException("Cannot apply for leave before joining date (" + employee.getJoiningDate() + ")");
            }
        }

        LeaveType leaveType = leaveTypeRepository.findById(request.getLeaveTypeId())
                .orElseThrow(() -> new IllegalArgumentException("Leave type not found with ID: " + request.getLeaveTypeId()));

        // WFH Bench Status Restriction
        if ("WFH".equalsIgnoreCase(leaveType.getCode())) {
            String dbBenchStatus = employeeRepository.findBenchStatusByEmployeeId(employeeId).orElse("NO");
            if ("YES".equalsIgnoreCase(dbBenchStatus)) {
                throw new IllegalArgumentException("Employees currently on Bench are not eligible to apply for Work From Home (WFH).");
            }
        }

        // Check 6-month employment rule for paid leaves (skip for unlimited leave types)
        if (leaveType.getDefaultDaysPerYear() > 0 && leaveType.getPaid() && !isEmployeeEligibleForPaidLeaves(employee)) {
            throw new IllegalArgumentException("You are not eligible for paid leaves yet. Paid leaves are available after 6 months of employment. Please use LOP instead.");
        }

        // Validate date range
        if (request.getEndDate().isBefore(request.getStartDate())) {
            throw new IllegalArgumentException("End date cannot be before start date");
        }

        // Validate that leave dates do not include weekends
//        LocalDate current = request.getStartDate();
//        while (!current.isAfter(request.getEndDate())) {
//            if (current.getDayOfWeek().getValue() > 5) {
//                throw new IllegalArgumentException("Cannot apply for leave on weekends. " + current + " is a " + current.getDayOfWeek());
//            }
//            current = current.plusDays(1);
//        }

        // Calculate total days if not provided
        Double totalDays = request.getTotalDays();
        if (totalDays == null) {
            totalDays = calculateTotalDays(request.getStartDate(), request.getEndDate());
        }

        // Validate that total days is greater than 0
        if (totalDays <= 0) {
            throw new IllegalArgumentException("Total leave days must be greater than 0. Please check your date range (weekends are excluded from calculation).");
        }

        // Check for overlapping leaves
        List<Leave> overlappingLeaves = leaveRepository.findOverlappingLeaves(
                employee, Leave.LeaveStatus.PENDING, request.getStartDate(), request.getEndDate());
        overlappingLeaves.addAll(leaveRepository.findOverlappingLeaves(
                employee, Leave.LeaveStatus.APPROVED, request.getStartDate(), request.getEndDate()));

        if (!overlappingLeaves.isEmpty()) {
            throw new IllegalArgumentException("Overlapping leave requests exist for the given date range");
        }

        // Calculate month-wise distribution of leave days
        Map<YearMonth, Double> dist = mapLeaveDaysByMonth(request.getStartDate(), request.getEndDate(), totalDays);
        if (dist.isEmpty() && totalDays > 0) {
            dist = Collections.singletonMap(YearMonth.now(), totalDays);
        }

        // Only check balance for limited leave types (defaultDaysPerYear > 0)
        if (leaveType.getDefaultDaysPerYear() > 0) {
            for (Map.Entry<YearMonth, Double> entry : dist.entrySet()) {
                YearMonth ym = entry.getKey();
                double days = entry.getValue();
                LeaveBalance bal = leaveBalanceRepository
                        .findByEmployeeAndLeaveTypeAndYearAndMonth(employee, leaveType, ym.getYear(), ym.getMonthValue())
                        .orElseGet(() -> createInitialLeaveBalance(employee, leaveType, ym.getYear(), ym.getMonthValue()));

                if (leaveType.getCode().equals("EARNED")) {
                    if (bal.getPendingDays().compareTo(BigDecimal.valueOf(2)) >= 0) {
                        throw new IllegalArgumentException("You already have " + bal.getPendingDays() + " days of Earned Leave pending approval in " + ym + ". Please wait for approval before applying for more.");
                    }
                }

                BigDecimal availableBalance = bal.getBalanceDays().subtract(bal.getPendingDays());
                if (availableBalance.compareTo(BigDecimal.ZERO) < 0) {
                    availableBalance = BigDecimal.ZERO;
                }

                if (availableBalance.compareTo(BigDecimal.valueOf(days)) < 0) {
                    throw new IllegalArgumentException("Insufficient leave balance in " + ym + ". Available: " +
                            availableBalance + " days (Current: " + bal.getBalanceDays() +
                            ", Pending: " + bal.getPendingDays() + "), Requested: " + days + " days");
                }
            }

            // Special handling for Earned Leave: max 2 days per request (simplified monthly limit)
            if (leaveType.getCode().equals("EARNED") && totalDays > 2) {
                int earnedDays = 2;
                int lopDays = (int) (totalDays - earnedDays);

                // Get LOP (Loss of Pay) Leave type
                LeaveType lopLeaveType = leaveTypeRepository.findByCode("LOP")
                        .orElseThrow(() -> new IllegalArgumentException("LOP leave type not found"));

                // Create Earned Leave record for 2 days
                Leave earnedLeave = new Leave();
                earnedLeave.setEmployee(employee);
                earnedLeave.setLeaveType(leaveType);
                earnedLeave.setStartDate(request.getStartDate());
                earnedLeave.setEndDate(request.getEndDate());
                earnedLeave.setTotalDays((double) earnedDays);
                earnedLeave.setReason(request.getReason());
                earnedLeave.setStatus(Leave.LeaveStatus.PENDING);
                earnedLeave = leaveRepository.save(earnedLeave);

                // Update earned leave balance month-wise
                Map<YearMonth, Double> distEarned = mapLeaveDaysByMonth(request.getStartDate(), request.getEndDate(), earnedDays);
                for (Map.Entry<YearMonth, Double> entry : distEarned.entrySet()) {
                    YearMonth ym = entry.getKey();
                    LeaveBalance bal = leaveBalanceRepository
                            .findByEmployeeAndLeaveTypeAndYearAndMonth(employee, leaveType, ym.getYear(), ym.getMonthValue())
                            .orElseGet(() -> createInitialLeaveBalance(employee, leaveType, ym.getYear(), ym.getMonthValue()));
                    bal.setPendingDays(bal.getPendingDays().add(BigDecimal.valueOf(entry.getValue())));
                    leaveBalanceRepository.save(bal);
                }

                // Create LOP Leave record for remaining days
                Leave lopLeave = new Leave();
                lopLeave.setEmployee(employee);
                lopLeave.setLeaveType(lopLeaveType);
                lopLeave.setStartDate(request.getStartDate());
                lopLeave.setEndDate(request.getEndDate());
                lopLeave.setTotalDays((double) lopDays);
                lopLeave.setReason(request.getReason() + " (Exceeds 2-day earned leave limit)");
                lopLeave.setStatus(Leave.LeaveStatus.PENDING);
                lopLeave = leaveRepository.save(lopLeave);

                // Update LOP leave balance month-wise
                Map<YearMonth, Double> distLop = mapLeaveDaysByMonth(request.getStartDate(), request.getEndDate(), lopDays);
                for (Map.Entry<YearMonth, Double> entry : distLop.entrySet()) {
                    YearMonth ym = entry.getKey();
                    LeaveBalance bal = leaveBalanceRepository
                            .findByEmployeeAndLeaveTypeAndYearAndMonth(employee, lopLeaveType, ym.getYear(), ym.getMonthValue())
                            .orElseGet(() -> createInitialLeaveBalance(employee, lopLeaveType, ym.getYear(), ym.getMonthValue()));
                    bal.setPendingDays(bal.getPendingDays().add(BigDecimal.valueOf(entry.getValue())));
                    leaveBalanceRepository.save(bal);
                }

                return mapToLeaveResponse(earnedLeave);
            }
        }

        Leave leave = new Leave();
        leave.setEmployee(employee);
        leave.setLeaveType(leaveType);
        leave.setStartDate(request.getStartDate());
        leave.setEndDate(request.getEndDate());
        leave.setTotalDays(totalDays);
        leave.setReason(request.getReason());
        leave.setStatus(Leave.LeaveStatus.PENDING);

        Leave savedLeave = leaveRepository.save(leave);

        // Update pending days in balance (only for limited leave types)
        if (leaveType.getDefaultDaysPerYear() > 0) {
            for (Map.Entry<YearMonth, Double> entry : dist.entrySet()) {
                YearMonth ym = entry.getKey();
                LeaveBalance bal = leaveBalanceRepository
                        .findByEmployeeAndLeaveTypeAndYearAndMonth(savedLeave.getEmployee(), leaveType, ym.getYear(), ym.getMonthValue())
                        .orElse(null);
                if (bal == null) {
                    bal = new LeaveBalance();
                    bal.setEmployee(savedLeave.getEmployee());
                    bal.setLeaveType(leaveType);
                    bal.setYear(ym.getYear());
                    bal.setMonth(ym.getMonthValue());
                    bal.setTotalDays(BigDecimal.valueOf(leaveType.getDefaultDaysPerYear()));
                    bal.setUsedDays(BigDecimal.ZERO);
                    bal.setPendingDays(BigDecimal.ZERO);
                    bal.setBalanceDays(BigDecimal.valueOf(leaveType.getDefaultDaysPerYear()));
                }
                bal.setPendingDays(bal.getPendingDays().add(BigDecimal.valueOf(entry.getValue())));
                leaveBalanceRepository.save(bal);
            }
        }

        return mapToLeaveResponse(savedLeave);
    }

    @Override
    @Transactional
    public EmployeeLeaveDataResponse getEmployeeLeaveData(Long employeeId, Integer year, Integer month) {
        return getEmployeeLeaveData(employeeId, year, month, false);
    }

    @Override
    @Transactional
    @Cacheable(value = CacheNames.LEAVES, key = "#employeeId + '_' + #year + '_' + #month + '_' + #isAdminOrHr")
    public EmployeeLeaveDataResponse getEmployeeLeaveData(Long employeeId, Integer year, Integer month, boolean isAdminOrHr) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Employee not found with ID: " + employeeId));

        // Get all active leave types
        List<LeaveType> allLeaveTypes = leaveTypeRepository.findAll().stream()
                .filter(LeaveType::getActive)
                .collect(Collectors.toList());

        List<EmployeeLeaveBalanceDetail> balanceDetails = new java.util.ArrayList<>();

        // Pre-fetch employee leaves once to avoid N+1 queries inside loop
        List<Leave> empLeaves = leaveRepository.findByEmployeeId(employee.getId());

        for (LeaveType leaveType : allLeaveTypes) {
            // Try to get existing balance
            LeaveBalance balance = leaveBalanceRepository
                    .findByEmployeeAndLeaveTypeAndYearAndMonth(employee, leaveType, year, month)
                    .orElseGet(() -> createInitialLeaveBalance(employee, leaveType, year, month));

            double approvedDaysSum = empLeaves.stream()
                    .filter(l -> l != null && l.getLeaveType() != null && l.getLeaveType().getId().equals(leaveType.getId()))
                    .filter(l -> l.getStatus() == Leave.LeaveStatus.APPROVED)
                    .mapToDouble(l -> l.getTotalDays() != null ? l.getTotalDays() : 0.0)
                    .sum();
            BigDecimal usedDaysVal = BigDecimal.valueOf(approvedDaysSum);

            EmployeeLeaveBalanceDetail detail = EmployeeLeaveBalanceDetail.builder()
                    .leaveTypeId(leaveType.getId())
                    .leaveTypeCode(leaveType.getCode())
                    .leaveTypeName(leaveType.getName())
                    .totalDays(balance.getTotalDays())
                    .usedDays(usedDaysVal)
                    .pendingDays(balance.getPendingDays())
                    .balanceDays(balance.getBalanceDays())
                    .carriedForwardDays(balance.getCarriedForwardDays())
                    .paid(leaveType.getPaid())
                    .build();

            balanceDetails.add(detail);
        }

        // Get leaves for the employee (or all leaves if admin/hr)
        List<Leave> leaves = isAdminOrHr ? leaveRepository.findAll() : empLeaves;
        
        LocalDate startOfMonth = LocalDate.of(year, month, 1);
        LocalDate endOfMonth = startOfMonth.plusMonths(1).minusDays(1);
        
        List<LeaveResponse> leaveResponses = leaves.stream()
                .filter(l -> l.getStartDate() != null && l.getEndDate() != null &&
                        !l.getStartDate().isAfter(endOfMonth) && !l.getEndDate().isBefore(startOfMonth))
                .map(this::mapToLeaveResponse)
                .collect(Collectors.toList());

        return EmployeeLeaveDataResponse.builder()
                .employeeId(employee.getId())
                .employeeCode(employee.getEmployeeCode())
                .employeeName(employee.getFirstName() + " " + employee.getLastName())
                .email(employee.getUser() != null ? employee.getUser().getEmail() : null)
                .department(employee.getDepartment())
                .designation(employee.getDesignation())
                .year(year)
                .month(month)
                .leaveBalances(balanceDetails)
                .leaves(leaveResponses)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<EmployeeSearchResultDto> searchEmployees(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String trimmed = query.trim();
        Pageable limitFifteen = PageRequest.of(0, 15);
        List<Employee> employees = employeeRepository.searchEmployees(trimmed, limitFifteen);
        return employees.stream()
                .map(e -> EmployeeSearchResultDto.builder()
                        .id(e.getId())
                        .employeeCode(e.getEmployeeCode())
                        .name(e.getFirstName() + (e.getLastName() != null ? " " + e.getLastName() : ""))
                        .department(e.getDepartment())
                        .designation(e.getDesignation())
                        .email(e.getUser() != null ? e.getUser().getEmail() : null)
                        .build())
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    @CacheEvict(value = CacheNames.LEAVES, allEntries = true)
    public void updateEmployeeDayStatus(UpdateEmployeeDayStatusRequest request) {
        if (request == null || request.getEmployeeId() == null || request.getDate() == null || request.getStatus() == null) {
            throw new IllegalArgumentException("Invalid status update request");
        }

        Employee employee = employeeRepository.findById(request.getEmployeeId())
                .orElseGet(() -> employeeRepository.findByUserId(request.getEmployeeId())
                        .orElseThrow(() -> new IllegalArgumentException("Employee not found with ID: " + request.getEmployeeId())));

        LocalDate date = request.getDate();
        String targetStatus = request.getStatus().trim().toUpperCase();

        Attendance attendance = attendanceRepository.findByEmployeeIdAndDate(employee.getId(), date)
                .orElseGet(() -> {
                    Attendance a = new Attendance();
                    a.setEmployee(employee);
                    a.setDate(date);
                    a.setCreatedBy("Admin/HR");
                    return a;
                });

        List<Leave> existingLeaves = leaveRepository.findApprovedLeavesByEmployeeAndDateRange(employee.getId(), date, date);

        if ("PRESENT".equalsIgnoreCase(targetStatus)) {
            removeOrSplitDateFromLeaves(existingLeaves, date);
            attendance.setStatus(AttendanceStatus.PRESENT);
            attendance.setIsLocked(true);
            if (attendance.getClockIn() == null) {
                attendance.setClockIn(date.atTime(10, 0));
            }
            if (attendance.getClockOut() == null) {
                attendance.setClockOut(date.atTime(19, 0));
            }
            attendance.setTotalHours(9.0);
            attendance.setNotes(request.getReason() != null && !request.getReason().isBlank() ? request.getReason() : "Marked Present by Admin/HR");
            attendance = attendanceRepository.save(attendance);
            syncAttendanceRegularizations(attendance, targetStatus);
        } else if ("ABSENT".equalsIgnoreCase(targetStatus)) {
            removeOrSplitDateFromLeaves(existingLeaves, date);
            attendance.setStatus(AttendanceStatus.ABSENT);
            attendance.setIsLocked(true);
            attendance.setClockIn(null);
            attendance.setClockOut(null);
            attendance.setTotalHours(0.0);
            attendance.setNotes(request.getReason() != null && !request.getReason().isBlank() ? request.getReason() : "Marked Absent by Admin/HR");
            attendance = attendanceRepository.save(attendance);
            syncAttendanceRegularizations(attendance, targetStatus);
        } else if ("WFH".equalsIgnoreCase(targetStatus)) {
            removeOrSplitDateFromLeaves(existingLeaves, date);
            attendance.setStatus(AttendanceStatus.WFH);
            attendance.setIsLocked(true);
            attendance.setNotes(request.getReason() != null && !request.getReason().isBlank() ? request.getReason() : "Marked WFH by Admin/HR");
            attendance = attendanceRepository.save(attendance);
            syncAttendanceRegularizations(attendance, targetStatus);

            LeaveType wfhType = leaveTypeRepository.findAll().stream()
                    .filter(lt -> "WFH".equalsIgnoreCase(lt.getCode()) || (lt.getName() != null && lt.getName().toLowerCase().contains("work from home")))
                    .findFirst()
                    .orElse(null);

            if (wfhType != null) {
                Leave leave = new Leave();
                leave.setEmployee(employee);
                leave.setLeaveType(wfhType);
                leave.setStartDate(date);
                leave.setEndDate(date);
                leave.setTotalDays(1.0);
                leave.setReason(request.getReason() != null && !request.getReason().isBlank() ? request.getReason() : "WFH assigned by Admin/HR");
                leave.setStatus(Leave.LeaveStatus.APPROVED);
                leave.setApprovedAt(LocalDateTime.now());
                leaveRepository.save(leave);
            }
        } else if ("LEAVE".equalsIgnoreCase(targetStatus)) {
            removeOrSplitDateFromLeaves(existingLeaves, date);
            attendance.setStatus(AttendanceStatus.LEAVE);
            attendance.setIsLocked(true);
            attendance.setClockIn(null);
            attendance.setClockOut(null);
            attendance.setTotalHours(0.0);
            attendance.setNotes(request.getReason() != null && !request.getReason().isBlank() ? request.getReason() : "Marked Leave by Admin/HR");
            attendance = attendanceRepository.save(attendance);
            syncAttendanceRegularizations(attendance, targetStatus);

            LeaveType targetLeaveType = null;
            if (request.getLeaveTypeId() != null) {
                targetLeaveType = leaveTypeRepository.findById(request.getLeaveTypeId()).orElse(null);
            }
            if (targetLeaveType == null) {
                targetLeaveType = leaveTypeRepository.findAll().stream()
                        .filter(lt -> !"WFH".equalsIgnoreCase(lt.getCode()))
                        .findFirst()
                        .orElse(null);
            }

            if (targetLeaveType != null) {
                Leave leave = new Leave();
                leave.setEmployee(employee);
                leave.setLeaveType(targetLeaveType);
                leave.setStartDate(date);
                leave.setEndDate(date);
                leave.setTotalDays(1.0);
                leave.setReason(request.getReason() != null && !request.getReason().isBlank() ? request.getReason() : "Leave assigned by Admin/HR");
                leave.setStatus(Leave.LeaveStatus.APPROVED);
                leave.setApprovedAt(LocalDateTime.now());
                leaveRepository.save(leave);
            }
        } else {
            throw new IllegalArgumentException("Unsupported day status: " + request.getStatus());
        }
    }

    private void syncAttendanceRegularizations(Attendance attendance, String targetStatus) {
        if (attendance == null || attendance.getId() == null) return;

        List<AttendanceRegularization> regs = regularizationRepository.findByAttendanceId(attendance.getId());
        if (regs != null && !regs.isEmpty()) {
            for (AttendanceRegularization reg : regs) {
                if ("PRESENT".equalsIgnoreCase(targetStatus)) {
                    reg.setStatus(RegularizationStatus.APPROVED);
                    reg.setApprovedAt(LocalDateTime.now());
                    reg.setReviewRemarks("Marked Present by Admin/HR");
                    reg.setReviewedBy("Admin/HR");
                } else {
                    reg.setStatus(RegularizationStatus.REJECTED);
                    reg.setRejectedAt(LocalDateTime.now());
                    reg.setReviewRemarks("Status overridden to " + targetStatus + " by Admin/HR");
                    reg.setReviewedBy("Admin/HR");
                }
                regularizationRepository.save(reg);
            }
        }
    }

    private void removeOrSplitDateFromLeaves(List<Leave> leaves, LocalDate targetDate) {
        if (leaves == null || leaves.isEmpty()) return;

        for (Leave l : new ArrayList<>(leaves)) {
            if (l == null || l.getStartDate() == null || l.getEndDate() == null) continue;
            if (l.getStatus() != Leave.LeaveStatus.APPROVED && l.getStatus() != Leave.LeaveStatus.PENDING) continue;

            LocalDate startDate = l.getStartDate();
            LocalDate endDate = l.getEndDate();

            if (targetDate.isBefore(startDate) || targetDate.isAfter(endDate)) {
                continue;
            }

            if (startDate.equals(targetDate) && endDate.equals(targetDate)) {
                // Case 1: Single day leave -> Cancel
                l.setStatus(Leave.LeaveStatus.CANCELLED);
                leaveRepository.save(l);
            } else if (startDate.equals(targetDate)) {
                // Case 2: Target date is start date -> Shrink start date forward
                LocalDate newStart = targetDate.plusDays(1);
                l.setStartDate(newStart);
                l.setTotalDays(calculateTotalDays(newStart, endDate));
                leaveRepository.save(l);
            } else if (endDate.equals(targetDate)) {
                // Case 3: Target date is end date -> Shrink end date backward
                LocalDate newEnd = targetDate.minusDays(1);
                l.setEndDate(newEnd);
                l.setTotalDays(calculateTotalDays(startDate, newEnd));
                leaveRepository.save(l);
            } else {
                // Case 4: Target date is in the middle -> Split into two leaves
                LocalDate firstSegEnd = targetDate.minusDays(1);
                LocalDate secondSegStart = targetDate.plusDays(1);

                l.setEndDate(firstSegEnd);
                l.setTotalDays(calculateTotalDays(startDate, firstSegEnd));
                leaveRepository.save(l);

                Leave secondLeave = new Leave();
                secondLeave.setEmployee(l.getEmployee());
                secondLeave.setLeaveType(l.getLeaveType());
                secondLeave.setStartDate(secondSegStart);
                secondLeave.setEndDate(endDate);
                secondLeave.setTotalDays(calculateTotalDays(secondSegStart, endDate));
                secondLeave.setReason(l.getReason());
                secondLeave.setStatus(l.getStatus());
                secondLeave.setApprovedBy(l.getApprovedBy());
                secondLeave.setApprovedAt(l.getApprovedAt());
                leaveRepository.save(secondLeave);
            }
        }
    }

    @Override
    @Transactional
    public EmployeeLeaveWfhSummaryDto getEmployeeLeaveWfhSummary(Long employeeId, Integer year, Integer month) {
        final int targetYear = (year != null) ? year : Year.now().getValue();
        final int targetMonth = (month != null) ? month : LocalDate.now().getMonthValue();

        Employee employee = employeeRepository.findById(employeeId)
                .orElseGet(() -> employeeRepository.findByUserId(employeeId)
                        .orElseThrow(() -> new IllegalArgumentException("Employee not found with ID: " + employeeId)));

        Long empId = employee.getId();

        LocalDate monthStart = LocalDate.of(targetYear, targetMonth, 1);
        LocalDate monthEnd = monthStart.with(TemporalAdjusters.lastDayOfMonth());

        // YTD range: Jan 1 of selected year -> monthEnd
        LocalDate ytdStart = LocalDate.of(targetYear, 1, 1);
        LocalDate ytdEnd = monthEnd;

        // Fetch all approved leaves for employee in YTD range
        List<Leave> approvedYtdLeaves = leaveRepository.findApprovedLeavesByEmployeeAndDateRange(empId, ytdStart, ytdEnd);
        if (approvedYtdLeaves == null) {
            approvedYtdLeaves = List.of();
        }

        // Fetch attendance records for employee in YTD range
        List<Attendance> ytdAttendances = attendanceRepository.findByEmployeeIdAndDateBetween(empId, ytdStart, ytdEnd);
        Map<LocalDate, Attendance> attendanceMap = (ytdAttendances != null) ? ytdAttendances.stream()
                .filter(a -> a != null && a.getDate() != null)
                .collect(Collectors.toMap(Attendance::getDate, a -> a, (e, r) -> e)) : Map.of();

        // Public holidays mapping (null-safe)
        Map<LocalDate, String> holidayMap = new HashMap<>();
        if (googleCalendarService != null) {
            try {
                List<HolidayDto> holidays = googleCalendarService.getPublicHolidays();
                if (holidays != null) {
                    for (HolidayDto h : holidays) {
                        if (h != null && h.getDate() != null && !h.getDate().isBlank()) {
                            try {
                                LocalDate d = LocalDate.parse(h.getDate().trim());
                                String title = (h.getTitle() != null && !h.getTitle().isBlank()) 
                                        ? h.getTitle() 
                                        : (h.getName() != null ? h.getName() : "Holiday");
                                holidayMap.put(d, title);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            } catch (Exception e) {
                // Ignore holiday service lookup errors
            }
        }

        // Active leave types mapping for fallback matching
        List<LeaveType> allActiveTypes = leaveTypeRepository.findAll().stream()
                .filter(LeaveType::getActive)
                .collect(Collectors.toList());

        LeaveType defaultWfhType = allActiveTypes.stream()
                .filter(lt -> "WFH".equalsIgnoreCase(lt.getCode()) || (lt.getName() != null && lt.getName().toLowerCase().contains("work from home")))
                .findFirst()
                .orElse(null);

        LeaveType defaultPaidType = allActiveTypes.stream()
                .filter(lt -> !"WFH".equalsIgnoreCase(lt.getCode()))
                .findFirst()
                .orElse(null);

        // Calculate YTD totals by traversing working days from Jan 1 -> monthEnd
        double ytdWfhTotal = 0.0;
        double ytdLeaveTotal = 0.0;

        LocalDate cur = ytdStart;
        while (!cur.isAfter(ytdEnd)) {
            DayOfWeek dow = cur.getDayOfWeek();
            boolean isWeekend = (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY);
            boolean isHoliday = holidayMap.containsKey(cur);
            Attendance att = attendanceMap.get(cur);
            boolean isAttWfh = att != null && att.getStatus() == AttendanceStatus.WFH;
            boolean isAttLeave = att != null && att.getStatus() == AttendanceStatus.LEAVE;

            boolean isPresent = att != null && !isAttWfh && !isAttLeave && (
                    att.getStatus() == AttendanceStatus.PRESENT || 
                    att.getStatus() == AttendanceStatus.LATE || 
                    att.getStatus() == AttendanceStatus.HALF_DAY || 
                    (att.getClockIn() != null && !att.getClockIn().toString().isBlank())
            );

            // Count Leave / WFH when employee is not present
            if (!isWeekend && !isPresent) {
                final LocalDate checkDate = cur;
                Leave matchingLeave = approvedYtdLeaves.stream()
                        .filter(l -> l != null && l.getStartDate() != null && l.getEndDate() != null && l.getLeaveType() != null)
                        .filter(l -> !checkDate.isBefore(l.getStartDate()) && !checkDate.isAfter(l.getEndDate()))
                        .findFirst()
                        .orElse(null);

                if (matchingLeave != null) {
                    boolean isWfh = "WFH".equalsIgnoreCase(matchingLeave.getLeaveType().getCode()) ||
                            (matchingLeave.getLeaveType().getName() != null && matchingLeave.getLeaveType().getName().toLowerCase().contains("work from home"));
                    double dayVal = (matchingLeave.getTotalDays() != null && matchingLeave.getTotalDays() < 1.0) ? matchingLeave.getTotalDays() : 1.0;
                    if (isWfh) {
                        ytdWfhTotal += dayVal;
                    } else {
                        ytdLeaveTotal += dayVal;
                    }
                } else if (isAttWfh) {
                    ytdWfhTotal += 1.0;
                } else if (isAttLeave) {
                    ytdLeaveTotal += 1.0;
                }
            }
            cur = cur.plusDays(1);
        }

        // Calendar Entries & Selected Month totals
        double monthWfhTotal = 0.0;
        double monthLeaveTotal = 0.0;
        Map<Long, Double> monthLeaveTypeTakenMap = new HashMap<>();

        List<EmployeeLeaveWfhSummaryDto.CalendarDayEntry> calendarEntries = new ArrayList<>();
        for (int day = 1; day <= monthEnd.getDayOfMonth(); day++) {
            LocalDate date = LocalDate.of(targetYear, targetMonth, day);
            DayOfWeek dow = date.getDayOfWeek();
            boolean isWeekend = (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY);
            boolean isHoliday = holidayMap.containsKey(date);
            String holidayTitle = holidayMap.get(date);

            Attendance att = attendanceMap.get(date);
            boolean isAttWfh = att != null && att.getStatus() == AttendanceStatus.WFH;
            boolean isAttLeave = att != null && att.getStatus() == AttendanceStatus.LEAVE;

            boolean isPresent = att != null && !isAttWfh && !isAttLeave && (
                    att.getStatus() == AttendanceStatus.PRESENT || 
                    att.getStatus() == AttendanceStatus.LATE || 
                    att.getStatus() == AttendanceStatus.HALF_DAY || 
                    (att.getClockIn() != null && !att.getClockIn().toString().isBlank())
            );

            Leave matchingLeave = null;
            if (!isWeekend && !isPresent) {
                matchingLeave = approvedYtdLeaves.stream()
                        .filter(l -> l != null && l.getStartDate() != null && l.getEndDate() != null && l.getLeaveType() != null)
                        .filter(l -> !date.isBefore(l.getStartDate()) && !date.isAfter(l.getEndDate()))
                        .findFirst()
                        .orElse(null);
            }

            boolean isLeave = false;
            boolean isWfh = false;
            String leaveCode = null;
            String leaveName = null;
            Double leaveDays = null;

            if (!isWeekend && !isPresent) {
                if (matchingLeave != null && matchingLeave.getLeaveType() != null) {
                    boolean wfh = "WFH".equalsIgnoreCase(matchingLeave.getLeaveType().getCode()) ||
                            (matchingLeave.getLeaveType().getName() != null && matchingLeave.getLeaveType().getName().toLowerCase().contains("work from home"));
                    if (wfh) {
                        isWfh = true;
                    } else {
                        isLeave = true;
                    }
                    leaveCode = matchingLeave.getLeaveType().getCode();
                    leaveName = matchingLeave.getLeaveType().getName();
                    leaveDays = matchingLeave.getTotalDays();

                    Long ltId = matchingLeave.getLeaveType().getId();
                    monthLeaveTypeTakenMap.put(ltId, monthLeaveTypeTakenMap.getOrDefault(ltId, 0.0) + 1.0);
                } else if (isAttWfh) {
                    isWfh = true;
                    if (defaultWfhType != null) {
                        leaveCode = defaultWfhType.getCode();
                        leaveName = defaultWfhType.getName();
                        Long ltId = defaultWfhType.getId();
                        monthLeaveTypeTakenMap.put(ltId, monthLeaveTypeTakenMap.getOrDefault(ltId, 0.0) + 1.0);
                    }
                } else if (isAttLeave) {
                    isLeave = true;
                    if (defaultPaidType != null) {
                        leaveCode = defaultPaidType.getCode();
                        leaveName = defaultPaidType.getName();
                        Long ltId = defaultPaidType.getId();
                        monthLeaveTypeTakenMap.put(ltId, monthLeaveTypeTakenMap.getOrDefault(ltId, 0.0) + 1.0);
                    }
                }
            }

            if (isWfh) {
                monthWfhTotal += 1.0;
            } else if (isLeave) {
                monthLeaveTotal += 1.0;
            }

            String dayStatus = null;
            if (isWfh) {
                dayStatus = "WFH";
            } else if (isLeave) {
                dayStatus = "LEAVE";
            } else if (isHoliday) {
                dayStatus = "HOLIDAY";
            } else if (isWeekend) {
                dayStatus = "WEEKEND";
            } else if (att != null && att.getStatus() != null) {
                dayStatus = att.getStatus().name();
            } else if (isPresent) {
                dayStatus = "PRESENT";
            } else {
                dayStatus = "ABSENT";
            }

            calendarEntries.add(EmployeeLeaveWfhSummaryDto.CalendarDayEntry.builder()
                    .date(date)
                    .dayOfWeek(dow.getDisplayName(TextStyle.SHORT, Locale.ENGLISH))
                    .isWeekend(isWeekend)
                    .isHoliday(isHoliday)
                    .holidayTitle(holidayTitle)
                    .isLeave(isLeave)
                    .isWfh(isWfh)
                    .isPresent(isPresent)
                    .status(dayStatus)
                    .leaveTypeCode(leaveCode)
                    .leaveTypeName(leaveName)
                    .totalDays(leaveDays)
                    .build());
        }

        // Leave Type Summaries
        List<EmployeeLeaveWfhSummaryDto.LeaveTypeSummaryItem> leaveTypeSummaries = new ArrayList<>();
        for (LeaveType lt : allActiveTypes) {
            double monthTaken = monthLeaveTypeTakenMap.getOrDefault(lt.getId(), 0.0);

            LeaveBalance balance = leaveBalanceRepository
                    .findAllByEmployeeAndLeaveTypeAndYearAndMonth(employee, lt, targetYear, targetMonth)
                    .stream().findFirst()
                    .orElseGet(() -> createInitialLeaveBalance(employee, lt, targetYear, targetMonth));

            leaveTypeSummaries.add(EmployeeLeaveWfhSummaryDto.LeaveTypeSummaryItem.builder()
                    .leaveTypeId(lt.getId())
                    .leaveTypeCode(lt.getCode())
                    .leaveTypeName(lt.getName())
                    .monthTakenDays(monthTaken)
                    .balanceDays(balance != null ? balance.getBalanceDays() : BigDecimal.ZERO)
                    .defaultDaysPerYear(lt.getDefaultDaysPerYear())
                    .paid(lt.getPaid())
                    .build());
        }

        String fullName = (employee.getFirstName() != null ? employee.getFirstName() : "") +
                (employee.getLastName() != null && !employee.getLastName().isBlank() ? " " + employee.getLastName() : "");

        return EmployeeLeaveWfhSummaryDto.builder()
                .employeeId(employee.getId())
                .employeeCode(employee.getEmployeeCode())
                .employeeName(fullName.trim())
                .department(employee.getDepartment())
                .designation(employee.getDesignation())
                .email(employee.getUser() != null ? employee.getUser().getEmail() : null)
                .selectedYear(targetYear)
                .selectedMonth(targetMonth)
                .monthLeaveTakenTotal(monthLeaveTotal)
                .monthWfhTakenTotal(monthWfhTotal)
                .ytdLeaveTakenTotal(ytdLeaveTotal)
                .ytdWfhTakenTotal(ytdWfhTotal)
                .calendarEntries(calendarEntries)
                .leaveTypeSummaries(leaveTypeSummaries)
                .build();
    }

    @Override
    @Transactional
    @CacheEvict(value = CacheNames.LEAVES, allEntries = true)
    public LeaveResponse updateLeave(Long id, UpdateLeaveRequest request, Long employeeId) {
        Leave leave = leaveRepository.findByIdAndEmployeeId(id, employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Leave not found with ID: " + id));

        if (leave.getStatus() != Leave.LeaveStatus.PENDING) {
            throw new IllegalArgumentException("Only pending leaves can be updated");
        }

        LocalDate oldStartDate = leave.getStartDate();
        LocalDate oldEndDate = leave.getEndDate();
        double oldTotalDays = leave.getTotalDays() != null ? leave.getTotalDays() : 0.0;

        if (request.getLeaveTypeId() != null) {
            LeaveType leaveType = leaveTypeRepository.findById(request.getLeaveTypeId())
                    .orElseThrow(() -> new IllegalArgumentException("Leave type not found with ID: " + request.getLeaveTypeId()));
            leave.setLeaveType(leaveType);
        }

        // WFH Bench Status Restriction
        if (leave.getLeaveType() != null && "WFH".equalsIgnoreCase(leave.getLeaveType().getCode())) {
            String dbBenchStatus = employeeRepository.findBenchStatusByEmployeeId(employeeId).orElse("NO");
            if ("YES".equalsIgnoreCase(dbBenchStatus)) {
                throw new IllegalArgumentException("Employees currently on Bench are not eligible to apply for Work From Home (WFH).");
            }
        }

        boolean datesChanged = false;
        LocalDate newStartDate = leave.getStartDate();
        LocalDate newEndDate = leave.getEndDate();

        if (request.getStartDate() != null) {
            leave.setStartDate(request.getStartDate());
            newStartDate = request.getStartDate();
            datesChanged = true;
        }

        if (request.getEndDate() != null) {
            leave.setEndDate(request.getEndDate());
            newEndDate = request.getEndDate();
            datesChanged = true;
        }

        // Validate date range if dates changed
        if (datesChanged) {
            if (newEndDate.isBefore(newStartDate)) {
                throw new IllegalArgumentException("End date cannot be before start date");
            }

            // Check if leave dates are before joining date
            if (leave.getEmployee().getJoiningDate() != null) {
                if (newStartDate.isBefore(leave.getEmployee().getJoiningDate())) {
                    throw new IllegalArgumentException("Cannot apply for leave before joining date (" + leave.getEmployee().getJoiningDate() + ")");
                }
                if (newEndDate.isBefore(leave.getEmployee().getJoiningDate())) {
                    throw new IllegalArgumentException("Cannot apply for leave before joining date (" + leave.getEmployee().getJoiningDate() + ")");
                }
            }
        }

        // Recalculate totalDays if dates changed but totalDays not provided
        if (datesChanged && request.getTotalDays() == null) {
            leave.setTotalDays(calculateTotalDays(newStartDate, newEndDate));
        } else if (request.getTotalDays() != null) {
            leave.setTotalDays(request.getTotalDays());
        }

        double newTotalDays = leave.getTotalDays() != null ? leave.getTotalDays() : 0.0;

        if (datesChanged || oldTotalDays != newTotalDays) {
            if (leave.getLeaveType() != null && leave.getLeaveType().getDefaultDaysPerYear() > 0) {
                // Revert old pending days month-wise
                Map<YearMonth, Double> oldDist = mapLeaveDaysByMonth(oldStartDate, oldEndDate, oldTotalDays);
                if (oldDist.isEmpty() && oldTotalDays > 0) {
                    oldDist = Collections.singletonMap(YearMonth.now(), oldTotalDays);
                }
                for (Map.Entry<YearMonth, Double> entry : oldDist.entrySet()) {
                    YearMonth ym = entry.getKey();
                    LeaveBalance bal = leaveBalanceRepository
                            .findByEmployeeAndLeaveTypeAndYearAndMonth(leave.getEmployee(), leave.getLeaveType(), ym.getYear(), ym.getMonthValue())
                            .orElse(null);
                    if (bal != null) {
                        bal.setPendingDays(bal.getPendingDays().subtract(BigDecimal.valueOf(entry.getValue())));
                        leaveBalanceRepository.save(bal);
                    }
                }

                // Add new pending days month-wise
                Map<YearMonth, Double> newDist = mapLeaveDaysByMonth(newStartDate, newEndDate, newTotalDays);
                if (newDist.isEmpty() && newTotalDays > 0) {
                    newDist = Collections.singletonMap(YearMonth.now(), newTotalDays);
                }
                for (Map.Entry<YearMonth, Double> entry : newDist.entrySet()) {
                    YearMonth ym = entry.getKey();
                    LeaveBalance bal = leaveBalanceRepository
                            .findByEmployeeAndLeaveTypeAndYearAndMonth(leave.getEmployee(), leave.getLeaveType(), ym.getYear(), ym.getMonthValue())
                            .orElse(null);
                    if (bal == null) {
                        bal = new LeaveBalance();
                        bal.setEmployee(leave.getEmployee());
                        bal.setLeaveType(leave.getLeaveType());
                        bal.setYear(ym.getYear());
                        bal.setMonth(ym.getMonthValue());
                        bal.setTotalDays(BigDecimal.valueOf(leave.getLeaveType().getDefaultDaysPerYear()));
                        bal.setUsedDays(BigDecimal.ZERO);
                        bal.setPendingDays(BigDecimal.ZERO);
                        bal.setBalanceDays(BigDecimal.valueOf(leave.getLeaveType().getDefaultDaysPerYear()));
                    }
                    bal.setPendingDays(bal.getPendingDays().add(BigDecimal.valueOf(entry.getValue())));
                    leaveBalanceRepository.save(bal);
                }
            }
        }

        if (request.getReason() != null) {
            leave.setReason(request.getReason());
        }

        if (request.getAttachmentUrl() != null) {
            leave.setAttachmentUrl(request.getAttachmentUrl());
        }

        Leave savedLeave = leaveRepository.save(leave);
        return mapToLeaveResponse(savedLeave);
    }

    @Override
    @Transactional
    @CacheEvict(value = CacheNames.LEAVES, allEntries = true)
    public void cancelLeave(Long id, Long employeeId) {
        Leave leave = leaveRepository.findByIdAndEmployeeId(id, employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Leave not found with ID: " + id));

        if (leave.getStatus() == Leave.LeaveStatus.CANCELLED) {
            throw new IllegalArgumentException("Leave is already cancelled");
        }

        if (leave.getStatus() == Leave.LeaveStatus.REJECTED) {
            throw new IllegalArgumentException("Cannot cancel rejected leave");
        }

        Map<YearMonth, Double> dist = mapLeaveDaysByMonth(leave.getStartDate(), leave.getEndDate(), leave.getTotalDays());
        if (dist.isEmpty() && leave.getTotalDays() != null) {
            dist = Collections.singletonMap(YearMonth.now(), leave.getTotalDays());
        }

        // If it was approved, restore used days before changing status (only for limited leave types)
        if (leave.getStatus() == Leave.LeaveStatus.APPROVED && leave.getLeaveType().getDefaultDaysPerYear() > 0) {
            for (Map.Entry<YearMonth, Double> entry : dist.entrySet()) {
                YearMonth ym = entry.getKey();
                LeaveBalance bal = leaveBalanceRepository
                        .findByEmployeeAndLeaveTypeAndYearAndMonth(leave.getEmployee(), leave.getLeaveType(), ym.getYear(), ym.getMonthValue())
                        .orElseThrow(() -> new IllegalArgumentException("Leave balance not found"));

                bal.setUsedDays(bal.getUsedDays().subtract(BigDecimal.valueOf(entry.getValue())));
                bal.setBalanceDays(bal.getBalanceDays().add(BigDecimal.valueOf(entry.getValue())));
                leaveBalanceRepository.save(bal);
            }
        }

        // If it was pending, restore pending days (only for limited leave types)
        if (leave.getStatus() == Leave.LeaveStatus.PENDING && leave.getLeaveType().getDefaultDaysPerYear() > 0) {
            for (Map.Entry<YearMonth, Double> entry : dist.entrySet()) {
                YearMonth ym = entry.getKey();
                LeaveBalance bal = leaveBalanceRepository
                        .findByEmployeeAndLeaveTypeAndYearAndMonth(leave.getEmployee(), leave.getLeaveType(), ym.getYear(), ym.getMonthValue())
                        .orElseThrow(() -> new IllegalArgumentException("Leave balance not found"));

                bal.setPendingDays(bal.getPendingDays().subtract(BigDecimal.valueOf(entry.getValue())));
                leaveBalanceRepository.save(bal);
            }
        }

        leave.setStatus(Leave.LeaveStatus.CANCELLED);
        leaveRepository.save(leave);
    }

    @Override
    @Transactional
    @CacheEvict(value = CacheNames.LEAVES, allEntries = true)
    public LeaveResponse approveLeave(Long id, ApproveLeaveRequest request, Long approverId) {
        Leave leave = leaveRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Leave not found with ID: " + id));

        if (leave.getStatus() != Leave.LeaveStatus.PENDING) {
            throw new IllegalArgumentException("Only pending leaves can be approved/rejected");
        }

        Employee approver = employeeRepository.findById(approverId)
                .orElseThrow(() -> new IllegalArgumentException("Approver not found with ID: " + approverId));

        Map<YearMonth, Double> dist = mapLeaveDaysByMonth(leave.getStartDate(), leave.getEndDate(), leave.getTotalDays());
        if (dist.isEmpty() && leave.getTotalDays() != null) {
            dist = Collections.singletonMap(YearMonth.now(), leave.getTotalDays());
        }

        if (request.getApproved()) {
            leave.setStatus(Leave.LeaveStatus.APPROVED);
            leave.setApprovedBy(approver);
            leave.setApprovedAt(LocalDateTime.now());

            // Update balance month-wise
            if (leave.getLeaveType().getDefaultDaysPerYear() > 0) {
                for (Map.Entry<YearMonth, Double> entry : dist.entrySet()) {
                    YearMonth ym = entry.getKey();
                    LeaveBalance bal = leaveBalanceRepository
                            .findByEmployeeAndLeaveTypeAndYearAndMonth(leave.getEmployee(), leave.getLeaveType(), ym.getYear(), ym.getMonthValue())
                            .orElseThrow(() -> new IllegalArgumentException("Leave balance not found"));
                    bal.setPendingDays(bal.getPendingDays().subtract(BigDecimal.valueOf(entry.getValue())));
                    bal.setUsedDays(bal.getUsedDays().add(BigDecimal.valueOf(entry.getValue())));
                    bal.setBalanceDays(bal.getBalanceDays().subtract(BigDecimal.valueOf(entry.getValue())));
                    leaveBalanceRepository.save(bal);
                }
            } else {
                for (Map.Entry<YearMonth, Double> entry : dist.entrySet()) {
                    YearMonth ym = entry.getKey();
                    LeaveBalance bal = leaveBalanceRepository
                            .findByEmployeeAndLeaveTypeAndYearAndMonth(leave.getEmployee(), leave.getLeaveType(), ym.getYear(), ym.getMonthValue())
                            .orElse(null);
                    if (bal == null) {
                        bal = new LeaveBalance();
                        bal.setEmployee(leave.getEmployee());
                        bal.setLeaveType(leave.getLeaveType());
                        bal.setYear(ym.getYear());
                        bal.setMonth(ym.getMonthValue());
                        bal.setTotalDays(BigDecimal.valueOf(leave.getLeaveType().getDefaultDaysPerYear()));
                        bal.setUsedDays(BigDecimal.ZERO);
                        bal.setPendingDays(BigDecimal.ZERO);
                        bal.setBalanceDays(BigDecimal.valueOf(leave.getLeaveType().getDefaultDaysPerYear()));
                    }
                    bal.setUsedDays((bal.getUsedDays() != null ? bal.getUsedDays() : BigDecimal.ZERO).add(BigDecimal.valueOf(entry.getValue())));
                    leaveBalanceRepository.save(bal);
                }
            }

            // Sync Attendance records for approved WFH or Leave date range
            if (leave.getLeaveType() != null) {
                boolean isWfh = "WFH".equalsIgnoreCase(leave.getLeaveType().getCode()) ||
                        (leave.getLeaveType().getName() != null && leave.getLeaveType().getName().toLowerCase().contains("work from home"));

                AttendanceStatus statusToSet = isWfh ? AttendanceStatus.WFH : AttendanceStatus.LEAVE;

                final Employee targetEmp = leave.getEmployee();
                LocalDate curDate = leave.getStartDate();
                LocalDate endDate = leave.getEndDate();
                while (curDate != null && endDate != null && !curDate.isAfter(endDate)) {
                    final LocalDate targetDate = curDate;
                    Attendance att = attendanceRepository.findByEmployeeIdAndDate(targetEmp.getId(), targetDate)
                            .orElseGet(() -> {
                                Attendance a = new Attendance();
                                a.setEmployee(targetEmp);
                                a.setDate(targetDate);
                                a.setCreatedBy("SYSTEM_LEAVE_APPROVAL");
                                return a;
                            });
                    att.setStatus(statusToSet);
                    if (att.getNotes() == null || att.getNotes().isBlank()) {
                        att.setNotes(isWfh ? "Approved Work From Home" : "Approved Leave: " + leave.getLeaveType().getName());
                    }
                    att.setUpdatedBy("SYSTEM_LEAVE_APPROVAL");
                    attendanceRepository.save(att);

                    curDate = curDate.plusDays(1);
                }
            }
        } else {
            leave.setStatus(Leave.LeaveStatus.REJECTED);
            leave.setRejectionReason(request.getRejectionReason());
            leave.setApprovedBy(approver);
            leave.setApprovedAt(LocalDateTime.now());

            // Restore pending days (only for limited leave types)
            if (leave.getLeaveType().getDefaultDaysPerYear() > 0) {
                for (Map.Entry<YearMonth, Double> entry : dist.entrySet()) {
                    YearMonth ym = entry.getKey();
                    LeaveBalance bal = leaveBalanceRepository
                            .findByEmployeeAndLeaveTypeAndYearAndMonth(leave.getEmployee(), leave.getLeaveType(), ym.getYear(), ym.getMonthValue())
                            .orElseThrow(() -> new IllegalArgumentException("Leave balance not found"));
                    bal.setPendingDays(bal.getPendingDays().subtract(BigDecimal.valueOf(entry.getValue())));
                    leaveBalanceRepository.save(bal);
                }
            }
        }

        Leave savedLeave = leaveRepository.save(leave);

        return mapToLeaveResponse(savedLeave);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeaveResponse> getPendingApprovals(Long approverId) {
        List<Leave.LeaveStatus> statuses = List.of(Leave.LeaveStatus.PENDING);
        List<Leave> leaves = leaveRepository.findByStatusIn(statuses);
        return leaves.stream().map(this::mapToLeaveResponse).collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeaveResponse> getPendingApprovals(Long approverId, Pageable pageable) {
        List<Leave.LeaveStatus> statuses = List.of(Leave.LeaveStatus.PENDING);
        return leaveRepository.findByStatusIn(statuses, pageable)
                .stream()
                .map(this::mapToLeaveResponse)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    @Cacheable(value = CacheNames.LEAVE_TYPES, key = "'all'")
    public List<LeaveTypeResponse> getAllLeaveTypes() {
        return leaveTypeRepository.findAll().stream()
                .filter(lt -> Boolean.TRUE.equals(lt.getActive()))
                .map(this::mapToLeaveTypeResponse)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeaveTypeResponse> getAvailableLeaveTypesForEmployee(Long employeeId) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Employee not found with ID: " + employeeId));

        boolean eligibleForPaidLeaves = isEmployeeEligibleForPaidLeaves(employee);

        return leaveTypeRepository.findAll().stream()
                .filter(LeaveType::getActive)
                .map(leaveType -> {
                    LeaveTypeResponse response = mapToLeaveTypeResponse(leaveType);
                    // Mark EARNED as not eligible for employees with < 6 months tenure
                    if (leaveType.getCode().equals("EARNED") && !eligibleForPaidLeaves) {
                        response.setEligible(false);
                    }
                    return response;
                })
                .collect(Collectors.toList());
    }



    private LeaveBalance createInitialLeaveBalance(Employee employee, LeaveType leaveType, Integer year, Integer month) {
        // Check 6-month employment rule for paid leaves
        boolean eligibleForPaidLeaves = isEmployeeEligibleForPaidLeaves(employee);

        BigDecimal monthlyAllocation;

        // Unlimited leave types (defaultDaysPerYear == 0) bypass 6-month check
        if (leaveType.getDefaultDaysPerYear() == 0) {
            // Unlimited leave types (WFH, LOP, etc.) - track usage but no limit
            monthlyAllocation = BigDecimal.ZERO; // No allocation, but we track usage
        } else if (leaveType.getPaid() && !eligibleForPaidLeaves) {
            // Employee not eligible for paid leaves yet
            monthlyAllocation = BigDecimal.ZERO;
        } else {
            // Calculate monthly allocation (yearly / 12)
            monthlyAllocation = BigDecimal.valueOf(leaveType.getDefaultDaysPerYear())
                    .divide(BigDecimal.valueOf(12), 2, java.math.RoundingMode.HALF_UP);
        }

        LeaveBalance balance = new LeaveBalance();
        balance.setEmployee(employee);
        balance.setLeaveType(leaveType);
        balance.setTotalDays(monthlyAllocation);
        balance.setUsedDays(BigDecimal.ZERO);
        balance.setPendingDays(BigDecimal.ZERO);
        balance.setBalanceDays(monthlyAllocation);
        balance.setCarriedForwardDays(BigDecimal.ZERO);
        balance.setYear(year);
        balance.setMonth(month);
        return leaveBalanceRepository.save(balance);
    }

    private boolean isEmployeeEligibleForPaidLeaves(Employee employee) {
        if (employee.getJoiningDate() == null) {
            return false;
        }

        LocalDate joiningDate = employee.getJoiningDate();
        LocalDate sixMonthsAfterJoining = joiningDate.plusMonths(6);
        
        return LocalDate.now().isAfter(sixMonthsAfterJoining) || 
               LocalDate.now().isEqual(sixMonthsAfterJoining);
    }

    private Double calculateTotalDays(LocalDate startDate, LocalDate endDate) {
        long totalDays = 0;
        LocalDate current = startDate;
        
        while (!current.isAfter(endDate)) {
            // Exclude weekends (Saturday = 6, Sunday = 7)
            if (current.getDayOfWeek().getValue() <= 5) {
                totalDays++;
            }
            current = current.plusDays(1);
        }
        
        return (double) totalDays;
    }

    private LeaveResponse mapToLeaveResponse(Leave leave) {
        return LeaveResponse.builder()
                .id(leave.getId())
                .employeeId(leave.getEmployee() != null ? leave.getEmployee().getId() : null)
                .employeeName(leave.getEmployee() != null ? 
                        leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName() : null)
                .employeeCode(leave.getEmployee() != null ? leave.getEmployee().getEmployeeCode() : null)
                .leaveTypeId(leave.getLeaveType() != null ? leave.getLeaveType().getId() : null)
                .leaveTypeName(leave.getLeaveType() != null ? leave.getLeaveType().getName() : null)
                .leaveTypeCode(leave.getLeaveType() != null ? leave.getLeaveType().getCode() : null)
                .startDate(leave.getStartDate())
                .endDate(leave.getEndDate())
                .totalDays(leave.getTotalDays())
                .reason(leave.getReason())
                .status(leave.getStatus())
                .approvedBy(leave.getApprovedBy() != null ? leave.getApprovedBy().getId() : null)
                .approvedByName(leave.getApprovedBy() != null ? 
                        leave.getApprovedBy().getFirstName() + " " + leave.getApprovedBy().getLastName() : null)
                .approvedAt(leave.getApprovedAt())
                .rejectionReason(leave.getRejectionReason())
//                .attachmentUrl(leave.getAttachmentUrl())
                .createdAt(leave.getCreatedAt())
                .updatedAt(leave.getUpdatedAt())
                .build();
    }

    private LeaveTypeResponse mapToLeaveTypeResponse(LeaveType leaveType) {
        LeaveTypeResponse response = LeaveTypeResponse.builder()
                .id(leaveType.getId())
                .code(leaveType.getCode())
                .name(leaveType.getName())
                .description(leaveType.getDescription())
                .defaultDaysPerYear(leaveType.getDefaultDaysPerYear())
                .paid(leaveType.getPaid())
                .requiresApproval(leaveType.getRequiresApproval())
                .active(leaveType.getActive())
                .maxCarryForwardDays(leaveType.getMaxCarryForwardDays())
                .build();
        response.setEligible(true); // Default to eligible, will be overridden in getAvailableLeaveTypesForEmployee if needed
//        hasMonthlyLimit(leaveType.getHasMonthlyLimit())
        return response;
    }

    public Map<YearMonth, Double> mapLeaveDaysByMonth(LocalDate startDate, LocalDate endDate, double totalDays) {
        Map<YearMonth, Integer> weekdaysMap = new HashMap<>();
        int totalWeekdays = 0;
        if (startDate == null || endDate == null) {
            return new HashMap<>();
        }
        LocalDate current = startDate;
        while (!current.isAfter(endDate)) {
            if (current.getDayOfWeek().getValue() <= 5) {
                YearMonth ym = YearMonth.from(current);
                weekdaysMap.put(ym, weekdaysMap.getOrDefault(ym, 0) + 1);
                totalWeekdays++;
            }
            current = current.plusDays(1);
        }

        Map<YearMonth, Double> distribution = new HashMap<>();
        if (totalWeekdays == 0) {
            return distribution;
        }

        for (Map.Entry<YearMonth, Integer> entry : weekdaysMap.entrySet()) {
            double portion = (double) entry.getValue() / totalWeekdays;
            distribution.put(entry.getKey(), portion * totalDays);
        }
        return distribution;
    }
}