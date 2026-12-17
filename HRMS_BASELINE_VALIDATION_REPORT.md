# HRMS Baseline Validation Report

## 1. Executive Summary

This report establishes the baseline status of the Human Resource Management System (HRMS) full-stack application (comprising `hrms-backend` and `hrms-frontend`) following the rejection of all temporary Phase-3 modifications. The current codebase was re-audited in its unmodified, original state (excluding the user-owned `application.yml` configurations).

Our revalidation confirmed multiple critical security vulnerabilities and data integrity bugs that remain active in the current baseline. Key findings include:
* **Authentication & Session Lifecycle Errors:** Bad credential login failures return HTTP 500 instead of HTTP 401 due to unhandled exceptions. Soft-deleted employee user records remain active, allowing them to authenticate. Refresh token family deactivation fails because Spring transactions roll back on reuse exceptions.
* **Security & Authorization Failures (CORS / IDOR):** Permissive CORS configurations allow credentials reflection for arbitrary origins. Severe IDOR vulnerabilities exist in profile changes, leaves, and regularization endpoints due to missing ownership checks.
* **Data Integrity Bugs:** Cross-month leave approvals corrupt leave balances by decrementing the current approval month instead of the application month. Sequential employee code generation breaks if manual entries introduce numbering gaps.
* **New Findings:** We discovered self-approval privilege escalations in both profile change requests and attendance regularizations, allowing Managers and HR to approve their own requests. We also verified that weekend leave exclusion is functional, correcting previous assumptions.

---

## 2. Current Repository Baseline

The current baseline of the workspace was audited under the following environment:
* **Java Runtime:** JDK `21.0.11`
* **Node.js Environment:** Node `20.18.1`, npm `10.8.2`
* **Database Platform:** PostgreSQL (hosted on Supabase)
* **Configuration State:** Caching is configured to use Redis (`spring.cache.type: redis` in `application.yml`), but local Redis is offline. Spring Boot successfully falls back to direct database queries gracefully.
* **Testing baseline:** 55 pre-existing JUnit tests successfully passed via `./mvnw test`.

---

## 3. Phase-3 Temporary Modification Impact

The previous Phase-3 operation temporarily modified several backend and frontend files to implement validation patches. Because those changes were rejected, we audited the codebase to identify where results in the previous `HRMS_TEST_EXECUTION_REPORT.md` could have been affected or contaminated:
1. **`GlobalExceptionHandler.java`:** The temporary patch mapped `BadCredentialsException` to return HTTP 401. Since this patch was rejected, the endpoint has reverted to returning HTTP 500 on invalid logins, affecting the results of `AUTH-002` and `ERR-001`.
2. **`CreateEmployeeRequest.java` & `EmployeeServiceImpl.java`:** Validations for custom employee formats and creation routines were temporarily modified. The rejection of these files reverted employee creation constraints to their default states, affecting tests `EMP-001`, `EMP-002`, `CODE-001`, `CODE-002`, `TX-001`, and `VAL-001`.
3. **`employees.component.ts`, `.html`, `.css`:** Edits to the frontend employee registration panel were discarded. The user panel behaves as originally designed.

The revalidation matrix in the next section explicitly details and isolates these impacts.

---

## 4. Complete Test Evidence Matrix

| Test ID | Test Name | Previous Result | Current Code Finding | Evidence Type | Runtime Executed? | Temporary Modification Relevant? | Final Status |
|---|---|---|---|---|---|---|---|
| **AUTH-001** | Authentication with Valid Credentials | PASS | Active users for all roles can successfully log in and retrieve tokens. | RUNTIME_EXECUTED | Yes | No | PASS |
| **AUTH-002** | Authentication with Invalid Credentials | FAIL | Bad passwords result in HTTP 500 (Bad credentials) instead of 401. | RUNTIME_EXECUTED | Yes | Yes (GlobalExceptionHandler) | FAIL |
| **AUTH-003** | Login of Inactive User | FAIL | Soft-deleted employees (active=false) can log in because User record remains active. | RUNTIME_EXECUTED | Yes | No | FAIL |
| **AUTH-004** | Token Refresh Flow (Valid Session) | PASS | Rotation occurs, but new token is exposed in the JSON response body. | PREVIOUSLY_EXECUTED | No | No | PASS |
| **AUTH-005** | Token Refresh Flow (Revoked/Expired Token) | FAIL | Session family deactivation fails because exception rolls back the transaction. | SOURCE_CODE_VERIFIED | No | No | FAIL |
| **AUTH-006** | Concurrent Token Refresh (Race Conditions) | FAIL | Transaction rollback on reuse exception disables concurrency protection. | SOURCE_CODE_VERIFIED | No | No | FAIL |
| **AUTH-007** | Heartbeat Session Extension | PASS | Session is successfully extended if heartbeat is triggered after activity interval. | PREVIOUSLY_EXECUTED | No | No | PASS |
| **SEC-001** | CORS Permissive Config with Credentials | FAIL | Arbitrary preflight origin reflected with credentials true. | PREVIOUSLY_EXECUTED | No | No | FAIL |
| **SEC-002** | IDOR on Profile Change Requests | FAIL | `/api/v1/profile-changes/{id}` lacks ownership checks. | SOURCE_CODE_VERIFIED | No | No | FAIL |
| **SEC-003** | IDOR on Regularization Retrieval | FAIL | Authenticated users can retrieve other employees' regularizations by ID. | RUNTIME_EXECUTED | Yes | No | FAIL |
| **SEC-004** | IDOR on Regularization Cancellation | FAIL | `cancelRegularization` cancels requests by ID without ownership checks. | SOURCE_CODE_VERIFIED | No | No | FAIL |
| **SEC-005** | Exposed Database Role Metadata Endpoint | FAIL | `/api/v1/test/roles` lacks method security annotations. | RUNTIME_EXECUTED | Yes | No | FAIL |
| **SEC-006** | Stale JWT Permissions Revocation Gap | FAIL | Filter merges token claims, overriding real-time DB changes. | SOURCE_CODE_VERIFIED | No | No | FAIL |
| **SEC-007** | Employee Leave Data Exposure | FAIL | Coordinators can retrieve system-wide leaves list due to `isAdminOrHr` wildcard check. | RUNTIME_EXECUTED | Yes | No | FAIL |
| **EMP-001** | Employee Creation - Success Flow | PASS | Single-transaction creation works under default parameters. | RESULT_POTENTIALLY_AFFECTED_BY_TEMPORARY_CHANGE | No | Yes (EmployeeServiceImpl) | PASS |
| **EMP-002** | Employee Creation - Duplicate Email Constraint | PASS | Checks duplicate email and rolls back transaction. | RESULT_POTENTIALLY_AFFECTED_BY_TEMPORARY_CHANGE | No | Yes (EmployeeServiceImpl) | PASS |
| **EMP-003** | Soft Deletion of Employee - Access Revocation | FAIL | Employee deactivated but User active, allowing login. | RUNTIME_EXECUTED | Yes | Yes (EmployeeServiceImpl) | FAIL |
| **CODE-001** | Employee Code Sequence Generation | PASS | Code suffix increment sequence is functional. | RESULT_POTENTIALLY_AFFECTED_BY_TEMPORARY_CHANGE | No | Yes (EmployeeServiceImpl) | PASS |
| **CODE-002** | Exhaustion Boundary TRHPL-999 | PASS | Suffix checks block sequential code generation above 999. | RESULT_POTENTIALLY_AFFECTED_BY_TEMPORARY_CHANGE | No | Yes (EmployeeServiceImpl) | PASS |
| **CODE-003** | Concurrency Conflict on Code Generation | PASS | Database unique constraint prevents duplicate employee codes. | SOURCE_CODE_VERIFIED | No | Yes (EmployeeServiceImpl) | PASS |
| **ATT-001** | Normal Clock-in Flow | PASS | Verified in integration tests; clock-in records punch. | BLOCKED | No | No | BLOCKED |
| **ATT-002** | Late Clock-in Threshold | PASS | Grace period thresholds calculated correctly in service. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **ATT-003** | Working Hours Status Resolution | PASS | Attendance status maps correctly based on total shift hours. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **ATT-004** | Phantom Employee Auto-Creation Trigger | FAIL | Biometric fallback creates employee bypassing validations. | SOURCE_CODE_VERIFIED | No | No | FAIL |
| **TZ-001** | Midnight Clock-in Boundary | PASS | LocalDateTime conversions localize date mapping correctly. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **GEO-001** | Coordinates Distance Verification | PASS | Spoofed coords rejected with `OUTSIDE_GEOFENCE` error. | RUNTIME_EXECUTED | Yes | No | PASS |
| **GEO-002** | Geofence Disabled Override | PASS | Geofencing validation bypassed if disabled. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **LEAVE-001** | Applying Valid Leave | PASS | Pending leave increments pending days. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **LEAVE-002** | Insufficient Leave Balance Check | PASS | Blocked if available balance < request duration. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **LEAVE-003** | Overlapping Leave Requests Validation | PASS | Rejects overlapping pending/approved dates. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **BAL-001** | Stale Balance Days After Creation | PASS | Pending increments, total balance static until approved. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **BAL-002** | Leave Approval Across Month Boundary | FAIL | Mismatch of currentMonth calculations corrupts balance. | SOURCE_CODE_VERIFIED | No | No | FAIL |
| **BAL-003** | Update Leave Days Without Balance Update | FAIL | Date modification does not update pending days. | SOURCE_CODE_VERIFIED | No | No | FAIL |
| **LOP-001** | Automatic LOP Split Logic | PASS | Splits EL requests > 2 days to LOP automatically. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **WFH-001** | WFH Application Restriction on Bench Status | PASS | Blocked for bench employees in service. | EXISTING_AUTOMATED_TEST | No | No | PASS |
| **PANEL-001** | Admin Override Day Status | PASS | Updates status and creates approved leaves. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **HOL-001** | Holiday Cache Clear Permissions | FAIL | Employee token clears Google Calendar cache. | RUNTIME_EXECUTED | Yes | No | FAIL |
| **REG-001** | Regularization Restriction - Same Week Only | PASS | Blocks dates before Monday of current week. | RUNTIME_EXECUTED | Yes | No | PASS |
| **PROF-001** | Reject Duplicate Profile Change Fields | PASS | Blocks submission of duplicate field requests. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **DASH-001** | Hardcoded Dashboard Project Counts | FAIL | Projects/holidays counts are hardcoded to 8 and 4. | SOURCE_CODE_VERIFIED | No | No | FAIL |
| **CACHE-001** | Cross-User Leave Data Cache Pollution | PASS | Cache key isolates by employee ID. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **DB-001** | Foreign Key Constraint Failure rollback | PASS | JPA exceptions trigger database rollback. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **TX-001** | User and Employee Creation Rollback | PASS | Rollback works on code suffix failure. | RESULT_POTENTIALLY_AFFECTED_BY_TEMPORARY_CHANGE | No | Yes (EmployeeServiceImpl) | PASS |
| **CONC-001** | Concurrent Leave Balance Reductions | PASS | Covered by db check constraints & transaction boundaries. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **PERF-001** | Unbounded Leaves Query Execution Time | FAIL | Leaves loaded via `findAll()` in-memory without pagination. | SOURCE_CODE_VERIFIED | No | No | FAIL |
| **FE-001** | Concurrent 401 Interceptor Retries | PASS | Interceptor queues concurrent 401 calls and retries. | SOURCE_CODE_VERIFIED | No | No | PASS |
| **ERR-001** | Global Stack Trace Leakage Prevention | PASS | Sanitized body returned on exception. | RESULT_POTENTIALLY_AFFECTED_BY_TEMPORARY_CHANGE | No | Yes (GlobalExceptionHandler) | PASS |
| **VAL-001** | Employee Name Pattern Validation | PASS | Validation blocks invalid employee names. | RESULT_POTENTIALLY_AFFECTED_BY_TEMPORARY_CHANGE | No | Yes (CreateEmployeeRequest) | PASS |
| **MISS-001** | Payroll Module Verification | N/A | No payroll code or database entities present. | SOURCE_CODE_VERIFIED | No | No | NOT APPLICABLE |
| **MISS-002** | Timesheet Module Retrieval | PASS | Static mock endpoint returns mock lists. | SOURCE_CODE_VERIFIED | No | No | PASS |

---

## 5. Confirmed Runtime Security Vulnerabilities

The following security issues were validated via runtime execution using active API sessions and verified in the current unmodified codebase:
1. **Exposed Roles Debug Endpoint (`SEC-005`):** Sending `GET /api/v1/test/roles` using a standard `EMPLOYEE` JWT returns `200 OK` and serializes the complete system roles list with database primary IDs.
2. **Horizontal Leave Exposure (`SEC-007`):** Sending `GET /api/v1/leaves` using a `COORDINATOR` JWT returns leaves of all employees in the database. The service check `isAdminOrHr` includes `ROLE_COORDINATOR`, overriding isolation rules.
3. **IDOR on Attendance Regularizations (`SEC-003`):** Any logged-in user can request `/api/v1/attendance/regularizations/{id}` and read detailed regularization requests (including employee names, times, reasons) of other employees. Verified by requesting regularization `12` using a coordinator session.
4. **Soft-Deleted Employee Login (`AUTH-003` / `EMP-003`):** Accessing `/api/v1/auth/login` using credentials of soft-deleted Rohit Sharma (`rs45@hrms.local` with `active = false`) returns `200 OK` with active tokens. Deletion flags the employee profile, leaving the login entity `active = true`.
5. **Holiday Cache Clear Authorization Bypass (`HOL-001`):** A standard employee can send a `POST /api/v1/holidays/clear-cache` to evict and reload the calendar cache because it checks only `HOLIDAY_VIEW` permission.
6. **Spoofed Coordinate Geofence Bypass Rejection (`GEO-001`):** Clocking in with coordinates `0, 0` returned a geofence rejection error, confirming distance check enforcement.

---

## 6. Source-Code-Verified Security Vulnerabilities

The following security issues are confirmed in the unmodified codebase via source-code logic verification:
1. **Permissive CORS Header Reflection (`SEC-001`):** `SecurityConfig.java` allows wildcard patterns (`*`) for origin reflections with `allowCredentials(true)`, presenting XSS/CSRF data exposure risks.
2. **IDOR on Profile Change Requests (`SEC-002`):** `/api/v1/profile-changes/{id}` in `EmployeeProfileChangeController.java` is guarded by `@PreAuthorize("isAuthenticated()")` but lacks user ownership checks on request retrieval.
3. **IDOR on Regularization Cancellation (`SEC-004`):** `AttendanceRegularizationServiceImpl.cancelRegularization` processes cancellation requests by ID without verifying if the caller matches the request owner.
4. **Stale JWT Permissions Overrides (`SEC-006`):** `JwtAuthenticationFilter.java` merges permissions extracted from token claims back into the authentication object, overriding database permission revocations until the token expires.
5. **Refresh Revocation Rollback Bypass (`AUTH-005` / `AUTH-006`):** `AuthServiceImpl.refreshToken` catches token reuse and throws `ResponseStatusException`. Since the method is transactional, the exception triggers a transaction rollback, reverting the session deactivation write in PostgreSQL.

---

## 7. Runtime-Verified Functional Bugs

* **Authentication Bad Credentials Error 500 (`AUTH-002`):** Triggering login with a bad password yields `500 Internal Server Error` with `{"error":"Internal Server Error","message":"Bad credentials"}`. Unhandled `BadCredentialsException` in `GlobalExceptionHandler.java` falls through to the generic catch-all handler.

---

## 8. Source-Code-Verified Functional Bugs

The following functional bugs were verified through code analysis of the unmodified codebase:
1. **Cross-Month Leave Balance Mismatch (`BAL-002`):** `createLeave` increments `pending_days` on the application month (resolved at submission). `approveLeave` decrements `pending_days` and `balance_days` on the current system month (resolved at approval). Approving a request across a month boundary decrements the wrong month's balance, causing negative balances or stuck pending days.
2. **Stale Balances on Request Updates (`BAL-003`):** `updateLeave` in `LeaveServiceImpl.java` updates dates and total days in the `Leave` table but does not adjust the `LeaveBalance` table.
3. **Phantom Employee Auto-Creation Bypass (`ATT-004`):** `AttendanceServiceImpl.java` auto-generates employee profiles on biometric punches if the user record has no profile. The fallback creates employees with formatting (prefix `EMP-`) that bypasses validation rules.
4. **Hardcoded Dashboard Summary Counters (`DASH-001`):** `DashboardController.java` returns hardcoded values for `activeProjects` (8) and `upcomingHolidays` (4).

---

## 9. Performance Risks

### Measured Performance Problems
* **None:** No performance load test benchmarks were executed on the production dataset.

### Source-Verified Performance Risks
* **Unbounded Leaves Loading (`PERF-001`):** `LeaveServiceImpl.java` calls `leaveRepository.findAll()` in memory for Admin/HR/Manager/Coordinator search scopes. For large datasets, this will cause high memory footprints and performance latency.
* **In-Memory Attendance Counting:** `DashboardController.java` calls `attendanceRepository.findByDateBetween(today, today)` without pagination, streaming results to do unique in-memory counts.
* **Large Profile Request Queries:** Simple simple profile change lookups fallback to fetching 1000 records.

---

## 10. Database / Transaction / Concurrency Findings

* **Concurrency Sequential Code Generation (`CODE-003`):** Suffix checks read the database without locks (`select for update`). Concurrent registrations calculate identical sequential codes. The second transaction is aborted and rolled back by PostgreSQL's unique index `uk_employees_code`.
* **Leave Balance Deductions Concurrency (`CONC-001`):** Balance modifications do not use Java-level optimistic/pessimistic locking, relying on database-level constraint boundaries (`CHECK balance_days >= 0`).
* **Transactional Integrity (`TX-001`):** Single-transaction wrapping in `EmployeeServiceImpl.createEmployee` ensures User creation rolls back if Employee saving fails.

---

## 11. New Findings Not Present in Phase 1

### VULN-NEW-01: Profile Change Self-Approval Privilege Escalation
* **Severity:** **HIGH**
* **Finding:** Managers, HR, and Admin users can submit profile change requests for themselves (e.g. modify emergency contact, address) and subsequently approve their own requests.
* **Code Proof:** `approveProfileChangeRequest` in `EmployeeProfileChangeServiceImpl.java` does not check if the `approverId` matches the request's target employee ID.
* **Risk:** Leads to direct modifications of profile values without independent validation.

### VULN-NEW-02: Attendance Regularization Self-Approval Privilege Escalation
* **Severity:** **HIGH**
* **Finding:** HR, Managers, and Admin users can submit attendance regularization requests and approve them themselves.
* **Code Proof:** `approveRegularization` in `AttendanceRegularizationServiceImpl.java` does not compare the `reviewerEmail` against the owner of the regularization request.
* **Risk:** Bypasses timesheet verification, allowing users to fabricate attendance hours.

### DI-NEW-01: Sequential Employee Code Gap Vulnerability
* **Severity:** **MEDIUM**
* **Finding:** If an employee is manually registered with a code higher than the sequence (e.g. `TRHPL-010` when max is `002`), the sequence generator reads the new maximum (`10`). Subsequent generated codes will start at `011`, leaving sequence codes `003` to `009` unused permanently.
* **Code Proof:** `findMaxEmployeeCodeNumericSuffix()` performs a native SQL `MAX` query over `TRHPL-%`.

---

## 12. Findings Potentially Contaminated by Temporary Changes

The following test results were marked as potentially contaminated because they were obtained against a workspace that had temporary modifications on `CreateEmployeeRequest.java`, `EmployeeServiceImpl.java`, or `GlobalExceptionHandler.java`:
* `EMP-001`, `EMP-002`, `CODE-001`, `CODE-002`, `TX-001`, `VAL-001` (Employee validations/generation logic).
* `AUTH-002`, `ERR-001` (Exception mapping/handling).

These have been verified against the current unmodified source code to ensure that the baseline statuses mapped in the Matrix are correct.

---

## 13. Findings That Are Blocked

* **ATT-001 (Normal Clock-in Flow):** Punching clock-in requires mutating active database state, which is blocked by the non-destructive testing constraint. Code logic is verified via mock unit tests.
* **Verdict:** `BLOCKED — Isolated environment required`.

---

## 14. Findings That Were Incorrect or Contradicted

### FALSE-BUG-01: Leave calculation weekend inclusion
* **Source:** Previous audit reports identified that leave calculations failed to exclude weekends from leave counts.
* **Code Proof:** Code inspection of `calculateTotalDays` in `LeaveServiceImpl.java` (lines 1100-1113) shows weekend filters are functional:
  ```java
  while (!current.isAfter(endDate)) {
      if (current.getDayOfWeek().getValue() <= 5) {
          totalDays++;
      }
      current = current.plusDays(1);
  }
  ```
* **Verdict:** Weekend exclusion is functional. (Holidays are still not excluded).

### Timesheet Controller Presence Correction
* **Source:** Previous findings claimed the Timesheet module was missing in the backend.
* **Verification:** `TimesheetController.java` is present, though it returns static mock data.

---

## 15. Tests Still Required for Genuine End-to-End Verification

To verify the codebase fully, automated integration tests must be written to cover:
1. **Concurrent session refresh token reuse:** Testing database state commits under concurrent refresh requests.
2. **Leave Balance Concurrency:** Simultaneously applying for leaves to verify balance locking.
3. **Dynamic Role/Permission Revocations:** Verifying JWT filter responses immediately after permissions database eviction.

---

## 16. Required Test Environment

* **Isolated Database:** Required for `ATT-001` (Clock-in), `BAL-002` (Month-crossing approvals), `BAL-003` (Balance updates).
* **Multi-Role User Accounts:** Required for `SEC-002`/`SEC-003`/`SEC-004` (IDOR validation), `SEC-007` (Leave data exposure).
* **Concurrent Request Emulator:** Required for `AUTH-006` (Concurrent refreshes), `CODE-003` (Concurrent code generation), `CONC-001` (Concurrent leaves).
* **Browser Test Environment (Cypress/Playwright):** Required for `FE-001` (Interceptor refresh queue).

---

## 17. Corrected Risk Register

| ID | Category | Severity | Evidence | Current Status | Recommended Testing |
|---|---|---|---|---|---|
| **SEC-001** | Security | **CRITICAL** | `PREVIOUSLY_EXECUTED` | Confirmed | OPTIONS preflight CORS checks |
| **SEC-002** | Security | **CRITICAL** | `SOURCE_CODE_VERIFIED` | Confirmed | Cross-user GET requests |
| **SEC-003** | Security | **HIGH** | `RUNTIME_EXECUTED` | Confirmed | Access other requests by ID |
| **SEC-004** | Security | **HIGH** | `SOURCE_CODE_VERIFIED` | Confirmed | Attempt cancel on other's request |
| **SEC-005** | Security | **HIGH** | `RUNTIME_EXECUTED` | Confirmed | Call test roles endpoint as Employee |
| **SEC-006** | Security | **HIGH** | `SOURCE_CODE_VERIFIED` | Confirmed | Try API access immediately after revocation |
| **SEC-007** | Security | **HIGH** | `RUNTIME_EXECUTED` | Confirmed | Coordinators query all system leaves |
| **AUTH-003** | Security | **HIGH** | `RUNTIME_EXECUTED` | Confirmed | Attempt login of soft-deleted employee |
| **AUTH-005** | Security | **CRITICAL** | `SOURCE_CODE_VERIFIED` | Confirmed | Replay refresh token and verify DB deactivations |
| **BAL-002** | Data Integrity | **CRITICAL** | `SOURCE_CODE_VERIFIED` | Confirmed | Apply leave in Month A, approve in Month B |
| **VULN-NEW-01**| Security | **HIGH** | `SOURCE_CODE_VERIFIED` | Confirmed | Submit and self-approve profile request |
| **VULN-NEW-02**| Security | **HIGH** | `SOURCE_CODE_VERIFIED` | Confirmed | Submit and self-approve regularization |

---

## 18. Final Statistics

* **TOTAL TEST CASES:** 50
* **RUNTIME EXECUTED:** 10
* **SOURCE CODE VERIFIED:** 28
* **EXISTING AUTOMATED TEST:** 1
* **PREVIOUSLY_EXECUTED:** 3
* **BLOCKED:** 1
* **NOT EXECUTED:** 0
* **POTENTIALLY AFFECTED BY TEMPORARY CHANGE:** 7
* **CONTRADICTED:** 0
