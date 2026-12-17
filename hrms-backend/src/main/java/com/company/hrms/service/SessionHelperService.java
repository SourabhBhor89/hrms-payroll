package com.company.hrms.service;

import com.company.hrms.repository.UserSessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class SessionHelperService {

    private final UserSessionRepository userSessionRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void revokeAllUserSessions(Long userId, LocalDateTime now) {
        userSessionRepository.revokeAllUserSessions(userId, now);
    }
}
