package study.traffic.service;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import study.traffic.model.Heartbeat;
import study.traffic.model.PresenceCount;
import study.traffic.repository.PresenceRepository;

@Service
public class PresenceService {
    private final PresenceRepository sessions;
    private final ProductService products;

    public PresenceService(PresenceRepository sessions, ProductService products) {
        this.sessions = sessions;
        this.products = products;
    }

    public void heartbeat(Heartbeat heartbeat) {
        if (heartbeat.userId() == null || heartbeat.tabId() == null) {
            throw StoreException.badRequest("userId and tabId are required");
        }
        try {
            sessions.refresh(heartbeat);
        } catch (DataIntegrityViolationException ex) {
            throw StoreException.badRequest("Invalid product");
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
