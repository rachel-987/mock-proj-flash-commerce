package fstr.mock.flash_commerce.catalog.application.port.out;

import java.util.UUID;

/** Coordinates cache loading only; never protects business writes. */
public interface ProductLoadLock {
    enum Result { ACQUIRED, BUSY, UNAVAILABLE }

    Result tryAcquire(UUID productId, String token);

    void release(UUID productId, String token);
}
