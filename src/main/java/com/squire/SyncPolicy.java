package com.squire;

import java.util.Map;

/**
 * How often the plugin talks to the server. Routine ingest is batched; notable events still go promptly.
 * Sidebar reads happen only while the panel is open, and only after a sync that actually changed something.
 */
final class SyncPolicy
{
	/** Game tick length in seconds. */
	static final double TICK_SECONDS = 0.6;
	/** Minimum gap between any two ingest POSTs (~4.8s), so a burst of loot or gear is one request. */
	static final int MIN_SYNC_GAP_TICKS = 8;
	/** Routine changes (XP, inventory, activity minutes) wait at least this long, even if the saved delay is shorter. */
	static final int MIN_ROUTINE_DELAY_SECONDS = 15;
	/** Default for new installs; existing players keep their saved value, floored by {@link #MIN_ROUTINE_DELAY_SECONDS}. */
	static final int DEFAULT_SYNC_DELAY_SECONDS = 20;
	/** Profile heartbeat when nothing else is pending (5 minutes). */
	static final int HEARTBEAT_TICKS = 500;
	/** While the panel is open, reload Home at most this often unless something notable happened. */
	static final long REFRESH_EVERY_MS = 60_000;
	/** Home refetches on show if the last successful load is older than this. */
	static final long HOME_STALE_MS = 60_000;

	private SyncPolicy()
	{
	}

	static int routineDelayTicks(int configuredSeconds)
	{
		int seconds = Math.max(MIN_ROUTINE_DELAY_SECONDS, configuredSeconds);
		return Math.max(1, (int) Math.ceil(seconds / TICK_SECONDS));
	}

	static boolean syncDue(int ticksSinceLogin, int progressReadDelayTicks, boolean syncSoon, int ticksSinceSync,
		int dirtyTicks, boolean urgent, int routineTicks)
	{
		if (ticksSinceLogin < progressReadDelayTicks)
		{
			return false;
		}
		if (ticksSinceLogin == progressReadDelayTicks || syncSoon || ticksSinceSync >= HEARTBEAT_TICKS)
		{
			return true;
		}
		return dirtyTicks >= 0 && ticksSinceSync >= MIN_SYNC_GAP_TICKS && (urgent || dirtyTicks >= routineTicks);
	}

	/** True when this ingest payload carries more than a profile heartbeat. */
	static boolean payloadChangesSidebar(Map<String, ?> payload)
	{
		if (payload == null)
		{
			return false;
		}
		for (String key : payload.keySet())
		{
			if (!"accountHash".equals(key) && !"sentAt".equals(key) && !"wantAccountMd".equals(key) && !"profile".equals(key))
			{
				return true;
			}
		}
		return false;
	}

	static boolean notablePayload(Map<String, ?> payload)
	{
		return payload != null && (payload.containsKey("events") || payload.containsKey("killCounts") || payload.containsKey("quests"));
	}

	/**
	 * Whether a finished sync should reload the sidebar now.
	 * Hidden panel: never (caller marks the data dirty). Open panel: notable events immediately,
	 * otherwise only when the payload changed something and the last reload is stale.
	 */
	static boolean refreshAfterSync(boolean panelShowing, boolean notable, boolean changed, long now, long lastRefreshAt)
	{
		if (!panelShowing)
		{
			return false;
		}
		if (notable)
		{
			return true;
		}
		return changed && now - lastRefreshAt >= REFRESH_EVERY_MS;
	}

	static boolean combinedSidebar(com.google.gson.JsonObject json)
	{
		return json != null && json.has("overview") && json.get("overview").isJsonObject();
	}

	/** Old servers 404 /api/sidebar with no account-missing JSON; fall back to the five Home reads. */
	static boolean sidebarEndpointMissing(int status, String error)
	{
		if (status != 404)
		{
			return false;
		}
		if (error == null || error.isBlank())
		{
			return true;
		}
		String lower = error.toLowerCase();
		return lower.contains("newer squire server") || lower.contains("needs a newer") || lower.contains("this page needs");
	}
}
