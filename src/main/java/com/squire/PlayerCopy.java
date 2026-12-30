package com.squire;

/**
 * Player-facing copy for chat access and errors. Technical detail stays in the logs.
 */
final class PlayerCopy
{
	static final String DISCORD_URL = CommunityLinks.DISCORD_URL;

	/** Welcome screen: how chat works before the player presses Continue. */
	static final String WELCOME_CHAT =
		"Squire works without AI: your synced plan still works. To chat in the plugin, add your own "
			+ "Anthropic, OpenAI, xAI or Google key in Settings, or connect Claude, ChatGPT and other apps over MCP. "
			+ "Chat on Squire's own models is invite-only for now.";

	/** Chat refused because this install has no invite and no key. Markdown so the Discord link is clickable. */
	static final String CHAT_NEEDS_ACCESS =
		"Chat on Squire's models is invite-only for now. Add your own Anthropic, OpenAI, xAI or Google key in Settings, "
			+ "or connect Claude or ChatGPT over MCP. Ask for access on [Discord](" + DISCORD_URL + ").";

	static final String CHAT_UNAVAILABLE =
		"Chat isn't available right now. Try again in a bit, or add your own key in Settings.";

	static final String CHAT_HTTP =
		"Squire couldn't chat just now. Try again in a moment.";

	static final String CHAT_SIGNED_OUT =
		"Squire lost this install's login. Press Continue on the welcome screen.";

	static final String SYNC_NOT_ON =
		"Squire isn't on yet. Press Continue on the welcome screen.";

	static final String SYNC_SIGNED_OUT =
		"Squire couldn't sync. Press Continue if you see the welcome screen, then try again.";

	static final String SYNC_FAILED =
		"Squire couldn't sync. Try again in a moment.";

	private PlayerCopy()
	{
	}

	/** Rewrite a chat error for the player. Unknown messages pass through unless they look developer-facing. */
	static String chatError(String message)
	{
		if (message == null || message.isBlank())
		{
			return "Something went wrong.";
		}
		if (needsAccess(message))
		{
			return CHAT_NEEDS_ACCESS;
		}
		if (containsAny(message, "model connection is unavailable", "AI_GATEWAY_API_KEY", "server/.env.local", "no model credentials"))
		{
			return CHAT_UNAVAILABLE;
		}
		if (message.contains("Free tier users do not have access"))
		{
			return "Your AI Gateway account is on the free tier, which can't use this model. Pick another model, or add credits in Vercel.";
		}
		if (containsAny(message, "Not authorized", "unauthorized"))
		{
			return CHAT_SIGNED_OUT;
		}
		if (looksTechnical(message) || containsAny(message, "Failed to connect", "Connection refused", "Couldn't reach"))
		{
			return CHAT_HTTP;
		}
		return message;
	}

	static String chatHttpError(int status, String body)
	{
		if (status == 401)
		{
			return CHAT_SIGNED_OUT;
		}
		String fromBody = chatError(body);
		if (needsAccess(body) || (fromBody != null && !fromBody.equals(body) && !CHAT_HTTP.equals(fromBody)))
		{
			return fromBody;
		}
		return CHAT_HTTP;
	}

	static String syncHttpError(int status)
	{
		return status == 401 ? SYNC_SIGNED_OUT : SYNC_FAILED;
	}

	/** Chatbox can't click markdown links, so show the URL in plain text. */
	static String forChatbox(String message)
	{
		if (message == null)
		{
			return "";
		}
		return message.replace("[Discord](" + DISCORD_URL + ")", "Discord: " + DISCORD_URL);
	}

	static boolean needsAccess(String message)
	{
		return message != null && containsAny(message,
			"private beta",
			"invite-only",
			"invite code",
			"Your AI keys",
			"Invite-only");
	}

	private static boolean looksTechnical(String message)
	{
		return containsAny(message,
			"Server returned ",
			"ingest token",
			".env.local",
			"INGEST_TOKEN",
			"AI_GATEWAY",
			"Exception",
			"HTTP ");
	}

	private static boolean containsAny(String message, String... needles)
	{
		for (String needle : needles)
		{
			if (message.contains(needle))
			{
				return true;
			}
		}
		return false;
	}
}
