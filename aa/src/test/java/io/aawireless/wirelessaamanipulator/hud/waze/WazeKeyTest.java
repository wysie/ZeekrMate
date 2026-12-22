package io.aawireless.wirelessaamanipulator.hud.waze;

import java.security.GeneralSecurityException;
import javax.crypto.AEADBadTagException;
import org.junit.Test;
import static org.junit.Assert.*;

public class WazeKeyTest {
    @Test public void recoverOnlyPermanentDamageWhileUnlocked() {
        Exception damaged = new GeneralSecurityException("cannot decrypt", new AEADBadTagException());
        assertTrue(WazeKey.recoverable(true, damaged));
        assertFalse(WazeKey.recoverable(false, damaged));
        assertFalse(WazeKey.recoverable(true, new GeneralSecurityException("temporarily unavailable", damaged)));
        assertFalse(WazeKey.recoverable(true, new SecurityException("permission denied")));
        assertFalse(WazeKey.save(null, null));
    }
}
