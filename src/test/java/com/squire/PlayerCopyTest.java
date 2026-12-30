package com.squire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlayerCopyTest
{
	@Test
	public void welcomeKeepsContinueAndExplainsChatAccess()
	{
		assertTrue(PlayerCopy.WELCOME_CHAT.contains("without AI"));
		assertTrue(PlayerCopy.WELCOME_CHAT.contains("Anthropic"));
		assertTrue(PlayerCopy.WELCOME_CHAT.contains("MCP"));
		assertTrue(PlayerCopy.WELCOME_CHAT.contains("invite-only"));
	}

	@Test
	public void inviteRefusalTellsThePlayerHowToChat()
	{
		String server = "Squire's chat is in private beta. Enter an invite code in Squire's settings (Beta access), or add your own API key "
			+ "(Anthropic, OpenAI, xAI or Google) under Your AI keys to chat now. Everything else in the plugin works without one.";
		assertEquals(PlayerCopy.CHAT_NEEDS_ACCESS, PlayerCopy.chatError(server));
		assertTrue(PlayerCopy.CHAT_NEEDS_ACCESS.contains(PlayerCopy.DISCORD_URL));
		assertTrue(PlayerCopy.forChatbox(PlayerCopy.CHAT_NEEDS_ACCESS).contains(PlayerCopy.DISCORD_URL));
		assertFalse(PlayerCopy.forChatbox(PlayerCopy.CHAT_NEEDS_ACCESS).contains("[Discord]"));
	}

	@Test
	public void developerErrorsStayOutOfTheChat()
	{
		assertEquals(PlayerCopy.CHAT_UNAVAILABLE, PlayerCopy.chatError("model connection is unavailable"));
		assertEquals(PlayerCopy.CHAT_UNAVAILABLE,
			PlayerCopy.chatError("The server has no model credentials. Add AI_GATEWAY_API_KEY to server/.env.local (or deploy to Vercel) and restart it."));
		assertEquals(PlayerCopy.CHAT_HTTP, PlayerCopy.chatError("Server returned 502: upstream"));
		assertEquals(PlayerCopy.CHAT_HTTP, PlayerCopy.chatError("Failed to connect to /127.0.0.1:1"));
		assertEquals(PlayerCopy.CHAT_SIGNED_OUT, PlayerCopy.chatHttpError(401, "unauthorized"));
		assertEquals(PlayerCopy.SYNC_SIGNED_OUT, PlayerCopy.syncHttpError(401));
		assertFalse(PlayerCopy.chatError("model connection is unavailable").contains(".env.local"));
		assertFalse(PlayerCopy.syncHttpError(401).contains("ingest"));
	}
}
