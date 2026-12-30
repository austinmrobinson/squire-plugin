package com.squire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;

public class SyncPolicyTest
{
	@Test
	public void routineDelayIsAtLeastFifteenSeconds()
	{
		assertEquals(25, SyncPolicy.routineDelayTicks(5));
		assertEquals(25, SyncPolicy.routineDelayTicks(15));
		assertEquals(34, SyncPolicy.routineDelayTicks(20));
	}

	@Test
	public void urgentSyncWaitsForTheMinimumGap()
	{
		assertFalse(SyncPolicy.syncDue(10, 3, false, 2, 1, true, 25));
		assertTrue(SyncPolicy.syncDue(10, 3, false, 8, 1, true, 25));
	}

	@Test
	public void routineSyncWaitsForTheBatchWindow()
	{
		assertFalse(SyncPolicy.syncDue(40, 3, false, 10, 10, false, 25));
		assertTrue(SyncPolicy.syncDue(40, 3, false, 25, 25, false, 25));
	}

	@Test
	public void heartbeatAndLoginStillSync()
	{
		assertTrue(SyncPolicy.syncDue(3, 3, false, 3, -1, false, 25));
		assertTrue(SyncPolicy.syncDue(20, 3, true, 1, -1, false, 25));
		assertTrue(SyncPolicy.syncDue(600, 3, false, 500, -1, false, 25));
	}

	@Test
	public void heartbeatPayloadDoesNotNeedASidebarReload()
	{
		Map<String, Object> heartbeat = new LinkedHashMap<>();
		heartbeat.put("accountHash", "1");
		heartbeat.put("sentAt", 1L);
		heartbeat.put("wantAccountMd", false);
		heartbeat.put("profile", Map.of("name", "Zezima"));
		assertFalse(SyncPolicy.payloadChangesSidebar(heartbeat));
		assertFalse(SyncPolicy.notablePayload(heartbeat));
	}

	@Test
	public void lootAndSkillsCountAsSidebarChanges()
	{
		Map<String, Object> loot = new LinkedHashMap<>();
		loot.put("accountHash", "1");
		loot.put("profile", Map.of());
		loot.put("events", java.util.List.of());
		assertTrue(SyncPolicy.payloadChangesSidebar(loot));
		assertTrue(SyncPolicy.notablePayload(loot));

		Map<String, Object> xp = new LinkedHashMap<>();
		xp.put("profile", Map.of());
		xp.put("skills", java.util.List.of());
		assertTrue(SyncPolicy.payloadChangesSidebar(xp));
		assertFalse(SyncPolicy.notablePayload(xp));
	}

	@Test
	public void sidebarReloadsOnlyWhenThePanelIsOpen()
	{
		assertFalse(SyncPolicy.refreshAfterSync(false, true, true, 100_000, 0));
		assertTrue(SyncPolicy.refreshAfterSync(true, true, true, 1_000, 0));
		assertFalse(SyncPolicy.refreshAfterSync(true, false, true, 10_000, 0));
		assertTrue(SyncPolicy.refreshAfterSync(true, false, true, 60_000, 0));
		assertFalse(SyncPolicy.refreshAfterSync(true, false, false, 120_000, 0));
	}

	@Test
	public void combinedSidebarNeedsAnOverviewObject()
	{
		JsonObject ok = new JsonObject();
		ok.add("overview", new JsonObject());
		assertTrue(SyncPolicy.combinedSidebar(ok));
		assertFalse(SyncPolicy.combinedSidebar(new JsonObject()));
		assertFalse(SyncPolicy.combinedSidebar(null));
	}

	@Test
	public void missingSidebarRouteFallsBackButAMissingAccountDoesNot()
	{
		assertTrue(SyncPolicy.sidebarEndpointMissing(404, "This page needs a newer Squire server. It should work after the next update."));
		assertTrue(SyncPolicy.sidebarEndpointMissing(404, null));
		assertFalse(SyncPolicy.sidebarEndpointMissing(404, "Nothing synced for this character yet. Log in and it syncs automatically, or press **Update now** in settings."));
		assertFalse(SyncPolicy.sidebarEndpointMissing(500, "Server returned 500."));
		assertFalse(SyncPolicy.sidebarEndpointMissing(0, "Couldn't reach the server."));
	}
}
