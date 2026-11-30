package study.traffic.service;

import lombok.RequiredArgsConstructor;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import study.traffic.domain.Heartbeat;
import study.traffic.domain.PresenceCount;
import study.traffic.repository.PresenceRepository;

@Service
@RequiredArgsConstructor
public class PresenceService {
    private final PresenceRepository sessions;
    private final ProductService products;

    public void heartbeat(Heartbeat heartbeat) {
        if (heartbeat.userId() == null || heartbeat.tabId() == null) {
            throw new BusinessException(BusinessErrorCode.MISSING_PRESENCE_IDS);
        }
        try {
            sessions.refresh(heartbeat.userId().toString(), heartbeat.tabId().toString(), heartbeat.productId());
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_PRESENCE_PRODUCT);
        }
    }

    public PresenceCount countActiveUsers() {
        return new PresenceCount(sessions.countActiveUsers());
    }

    public PresenceCount countActiveUsersForProduct(long id) {
        products.findById(id);
        return new PresenceCount(sessions.countActiveUsersForProduct(id));
    }
}
