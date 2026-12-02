package ru.spark108.teamevents.integration;

import com.google.gson.JsonObject;
import org.junit.Test;
import ru.spark108.teamevents.integration.IntegrationProviders.Island;
import ru.spark108.teamevents.integration.IntegrationProviders.Member;
import ru.spark108.teamevents.integration.IntegrationProviders.Role;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class SkyblockAccessTest {
    @Test
    public void trustRosterRequiresConfigurationAndOwnerIdStaysStable() throws Exception {
        UUID owner = new UUID(0, 1);
        UUID teamId = new UUID(0, 2);
        UUID guest = new UUID(0, 3);
        List<Island> islands = Collections.singletonList(new Island(teamId, "", owner, 4,
                Arrays.asList(new Member(guest, "Guest", Role.TRUST, 0), new Member(owner, "Owner", Role.LEADER, 1))));
        SkyblockAccess trustEnabled = new SkyblockAccess(true, true, () -> (player, trust) -> islands);
        SkyblockAccess trustDisabled = new SkyblockAccess(true, false, () -> (player, trust) -> islands);

        JsonObject snapshot = trustEnabled.lookup(guest).get(0);
        assertEquals(teamId.toString(), snapshot.get("id").getAsString());
        assertEquals("Команда игрока Owner", snapshot.get("name").getAsString());
        assertEquals(2, snapshot.getAsJsonArray("members").size());
        assertTrue(trustDisabled.lookup(guest).isEmpty());
        assertEquals(1, trustDisabled.lookup(owner).get(0).getAsJsonArray("members").size());
    }

    @Test
    public void providerOutageCannotBeMistakenForMembershipAbsence() throws Exception {
        SkyblockAccess absent = new SkyblockAccess(true, true, () -> (player, trust) -> Collections.emptyList());
        assertTrue(absent.lookup(UUID.randomUUID()).isEmpty());

        try {
            new SkyblockAccess(true, true, () -> null).lookup(UUID.randomUUID());
            fail("Missing provider was treated as a solo result");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("unavailable"));
        }
    }
}
