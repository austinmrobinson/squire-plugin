package com.squire;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.BufferedReader;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Talks to the Squire agent (eve) over its session HTTP API: create a session, post messages,
 * and follow the NDJSON event stream for each turn.
 */
@Slf4j
class ChatClient
{
	interface Listener
	{
		/** Assistant text as it streams in. */
		void onDelta(String text);

		/** One assistant text block finished (a turn can have several around tool calls). */
		void onBlockCompleted();

		/** The agent started calling tools. */
		void onToolUse(String description);

		/** A piece of the model's (summarized) thinking. */
		default void onReasoning(String delta)
		{
		}

		/** One block of thinking finished. */
		default void onReasoningDone()
		{
		}

		/** The raw tool calls the agent made (callId, kind, toolName, input), for the Steps panel. */
		default void onActions(JsonArray actions)
		{
		}

		/** A tool call finished; output is the tool's result (MCP content or plain JSON). */
		default void onActionResult(String callId, JsonElement output, boolean ok)
		{
		}

		void onError(String message);

		/** The turn is over and the session is ready for another message. */
		void onDone();
	}

	private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
	/** Reconnects in a row that get no new events before the turn is given up as lost (progress resets the count). */
	private static final int MAX_STREAM_RECONNECTS = 6;
	private static final long MAX_RECONNECT_DELAY_MS = 4_000;
	private static final long NOT_READY_RETRY_MS = 20_000;

	private final OkHttpClient http;
	private final Gson gson;
	private final Supplier<String> endpoint;
	private final Supplier<String> token;
	private final Supplier<String> model;
	/** The logged-in account's hash, so the agent's memory is kept per account (null when logged out). */
	private Supplier<String> account = () -> null;
	// The connection's thread; turns run one at a time, in order (see enqueue)
	private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r ->
	{
		Thread t = new Thread(r, "squire-chat");
		t.setDaemon(true);
		return t;
	});
	// Turns waiting their go; each is handed a callback to run when it's finished (retries included)
	private final java.util.ArrayDeque<java.util.function.Consumer<Runnable>> turns = new java.util.ArrayDeque<>();
	private boolean turnRunning;

	private volatile String sessionId;
	// Absolute count of stream events already consumed, so each turn reads only its own events
	private volatile int streamIndex;
	private volatile Call activeStream;

	ChatClient(OkHttpClient http, Gson gson, Supplier<String> endpoint, Supplier<String> token, Supplier<String> model)
	{
		this.model = model;
		// Streams stay open while the model thinks and tools run
		this.http = http.newBuilder().readTimeout(90, TimeUnit.SECONDS).build();
		this.gson = gson;
		this.endpoint = endpoint;
		this.token = token;
	}

	void setAccount(Supplier<String> account)
	{
		this.account = account;
	}

	void send(String message, Map<String, Object> clientContext, Listener listener)
	{
		send(message, java.util.List.of(), clientContext, listener, null);
	}

	/** The server session this conversation continues (saved with the chat history). */
	String sessionId()
	{
		return sessionId;
	}

	/** The index of the next stream event; a resumed session reads on from here, not from the start. */
	int streamIndex()
	{
		return streamIndex;
	}

	void resume(String sessionId, int streamIndex)
	{
		this.sessionId = sessionId;
		this.streamIndex = streamIndex;
	}

	/**
	 * Sends a message; with attachments it goes as content parts (text, then files/images). {@code recap} is the
	 * conversation so far, sent only if the server has to start a new session for it (e.g. a chat reopened
	 * from the history after its session expired), so the agent still has the earlier messages.
	 */
	void send(String message, java.util.List<Attachment> attachments, Map<String, Object> clientContext, Listener listener, String recap)
	{
		pendingRecap = recap;
		Object content = message;
		if (!attachments.isEmpty())
		{
			java.util.List<Object> parts = new java.util.ArrayList<>();
			Map<String, Object> text = new LinkedHashMap<>();
			text.put("type", "text");
			text.put("text", message.isEmpty() ? "(see attached)" : message);
			parts.add(text);
			attachments.forEach(a -> parts.add(a.toPart()));
			content = parts;
		}
		Object body = content;
		enqueue(done -> attempt(body, clientContext, listener, System.currentTimeMillis() + NOT_READY_RETRY_MS, 250, done));
	}

	/** Run turns one after another: the next starts only when the one before calls its finished callback. */
	private void enqueue(java.util.function.Consumer<Runnable> turn)
	{
		synchronized (turns)
		{
			turns.add(turn);
			if (turnRunning)
			{
				return;
			}
			turnRunning = true;
		}
		worker.execute(this::nextTurn);
	}

	private void nextTurn()
	{
		java.util.function.Consumer<Runnable> turn;
		synchronized (turns)
		{
			turn = turns.poll();
			if (turn == null)
			{
				turnRunning = false;
				return;
			}
		}
		turn.accept(() ->
		{
			try
			{
				worker.execute(this::nextTurn);
			}
			catch (RejectedExecutionException shutDown)
			{
				// The chat closed
			}
		});
	}

	/** Send the message and follow the reply. While the session is still starting, try again shortly (without blocking). */
	private void attempt(Object body, Map<String, Object> clientContext, Listener listener, long deadline, long backoff, Runnable done)
	{
		try
		{
			if (!postMessage(body, clientContext, deadline))
			{
				worker.schedule(() -> attempt(body, clientContext, listener, deadline, Math.min(backoff * 2, 2000), done),
					backoff, TimeUnit.MILLISECONDS);
				return;
			}
		}
		catch (Exception e)
		{
			log.warn("Squire chat failed", e);
			listener.onError(e.getMessage() != null ? e.getMessage() : e.toString());
			done.run();
			return;
		}
		follow(listener, new Turn(sessionId), done);
	}

	/** One turn's progress across stream connections. */
	private static final class Turn
	{
		final String session;
		boolean started;
		// One failure is reported as both turn.failed and session.failed: show it once, and don't reconnect after it
		boolean failed;
		/** Connections in a row that brought no new events. */
		int stalled;
		IOException lastError;

		Turn(String session)
		{
			this.session = session;
		}
	}

	/**
	 * Follow the turn's stream to the end. A long answer spans several connections (the server renews the stream), so
	 * only connections that bring nothing new count toward giving up, and those reconnect after a growing pause
	 * (scheduled on the worker, never blocking it).
	 */
	private void follow(Listener listener, Turn turn, Runnable done)
	{
		if (turn.session == null || !turn.session.equals(sessionId))
		{
			// The chat was reset (New chat) while a reconnect was waiting
			done.run();
			return;
		}
		int before = streamIndex;
		boolean finished;
		try
		{
			finished = readStream(listener, turn);
		}
		catch (IOException e)
		{
			if (e instanceof HttpError && ((HttpError) e).status < 500 && ((HttpError) e).status != 429)
			{
				// The server refused the stream (expired session, auth): retrying won't help
				log.warn("Squire chat stream failed", e);
				listener.onError(e.getMessage() != null ? e.getMessage() : e.toString());
				done.run();
				return;
			}
			turn.lastError = e;
			finished = false;
		}
		if (finished)
		{
			done.run();
			return;
		}
		turn.stalled = streamIndex > before ? 0 : turn.stalled + 1;
		if (turn.stalled > MAX_STREAM_RECONNECTS)
		{
			log.warn("Squire chat stream lost", turn.lastError);
			listener.onError("Lost connection to the chat stream");
			done.run();
			return;
		}
		long delay = turn.stalled == 0 ? 0 : Math.min(250L << (turn.stalled - 1), MAX_RECONNECT_DELAY_MS);
		log.debug("Chat stream reconnecting from {} in {}ms", streamIndex, delay);
		worker.schedule(() -> follow(listener, turn, done), delay, TimeUnit.MILLISECONDS);
	}

	/** Stops the in-flight turn; the stream then reports turn.cancelled and the session waits again. */
	void cancel()
	{
		String id = sessionId;
		if (id == null)
		{
			return;
		}
		Request request = authed(url("eve/v1/session/" + id + "/cancel"))
			.post(RequestBody.create(JSON, "{}"))
			.build();
		http.newCall(request).enqueue(new okhttp3.Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("Cancel failed", e);
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				response.close();
			}
		});
	}

	/** Forget the conversation; the next message starts a fresh session. */
	void reset()
	{
		Call stream = activeStream;
		if (stream != null)
		{
			stream.cancel();
		}
		sessionId = null;
		streamIndex = 0;
	}

	void shutdown()
	{
		reset();
		worker.shutdownNow();
	}

	private volatile String pendingRecap;

	/** Post the message; false when the session isn't ready for it yet (and there's still time to wait). */
	private boolean postMessage(Object message, Map<String, Object> clientContext, long deadline) throws IOException
	{
		Map<String, Object> body = new LinkedHashMap<>();
		String recap = pendingRecap;
		if (sessionId == null && recap != null && !recap.isEmpty())
		{
			// A fresh session for an existing conversation: lead with what was said before
			java.util.List<Object> parts = new java.util.ArrayList<>();
			Map<String, Object> earlier = new LinkedHashMap<>();
			earlier.put("type", "text");
			earlier.put("text", "Earlier in this conversation (restored from the chat history):\n\n" + recap + "\n\n---\nThe player's new message:");
			parts.add(earlier);
			if (message instanceof java.util.List)
			{
				parts.addAll((java.util.List<?>) message);
			}
			else
			{
				Map<String, Object> text = new LinkedHashMap<>();
				text.put("type", "text");
				text.put("text", message);
				parts.add(text);
			}
			body.put("message", parts);
		}
		else
		{
			body.put("message", message);
		}
		if (clientContext != null && !clientContext.isEmpty())
		{
			body.put("clientContext", clientContext);
		}

		if (sessionId == null)
		{
			JsonObject created = postJson("eve/v1/session", body);
			sessionId = created.get("sessionId").getAsString();
			streamIndex = 0;
			return true;
		}

		try
		{
			postJson("eve/v1/session/" + sessionId, body);
			return true;
		}
		catch (HttpError e)
		{
			if (e.status == 409 && System.currentTimeMillis() < deadline && (e.body == null || !e.body.contains("session_not_active")))
			{
				// session_not_ready: the durable inbox is still starting
				return false;
			}
			if (e.status == 404 || e.status == 410 || (e.status == 409 && e.body != null && e.body.contains("session_not_active")))
			{
				// Session expired, ended or was reset: start a new one with this message (and the recap)
				sessionId = null;
				return postMessage(message, clientContext, deadline);
			}
			throw e;
		}
	}

	/** Read one connection of the turn's stream. True when the turn is over (or cancelled); false to reconnect. */
	private boolean readStream(Listener listener, Turn turn) throws IOException
	{
		HttpUrl url = url("eve/v1/session/" + sessionId + "/stream").newBuilder()
			.addQueryParameter("startIndex", Integer.toString(streamIndex))
			.build();
		Call call = http.newCall(authed(url).get().build());
		activeStream = call;
		try (Response response = call.execute())
		{
			if (!response.isSuccessful())
			{
				throw new HttpError(response.code(), bodyText(response));
			}
			ResponseBody body = response.body();
			if (body == null)
			{
				throw new IOException("Empty stream response");
			}
			BufferedReader reader = new BufferedReader(body.charStream());
			String line;
			while ((line = reader.readLine()) != null)
			{
				if (line.isBlank())
				{
					continue;
				}
				streamIndex++;
				JsonObject event = gson.fromJson(line, JsonObject.class);
				String type = event.get("type").getAsString();
				JsonObject data = event.has("data") && event.get("data").isJsonObject() ? event.getAsJsonObject("data") : new JsonObject();

				switch (type)
				{
					case "turn.started":
						turn.started = true;
						break;
					case "message.appended":
						listener.onDelta(string(data, "messageDelta"));
						break;
					case "message.completed":
						listener.onBlockCompleted();
						break;
					case "actions.requested":
						listener.onToolUse(describeActions(data));
						if (data.has("actions") && data.get("actions").isJsonArray())
						{
							listener.onActions(data.getAsJsonArray("actions"));
						}
						break;
					case "reasoning.appended":
						listener.onReasoning(string(data, "reasoningDelta"));
						break;
					case "reasoning.completed":
						listener.onReasoningDone();
						break;
					case "action.result":
					{
						JsonObject result = data.has("result") && data.get("result").isJsonObject() ? data.getAsJsonObject("result") : new JsonObject();
						listener.onActionResult(string(result, "callId"), result.get("output"), "completed".equals(string(data, "status")) || !data.has("status"));
						break;
					}
					case "turn.failed":
					case "session.failed":
						if (!turn.failed)
						{
							turn.failed = true;
							listener.onError(string(data, "message"));
						}
						if ("session.failed".equals(type))
						{
							// The session can't take more turns; the next message starts a new one
							sessionId = null;
							return true;
						}
						break;
					case "session.waiting":
					case "session.completed":
						// A waiting event before our turn began belongs to an earlier turn
						if (turn.started || "session.completed".equals(type))
						{
							if ("session.completed".equals(type))
							{
								sessionId = null;
							}
							listener.onDone();
							return true;
						}
						break;
					default:
						break;
				}
			}
		}
		catch (IOException e)
		{
			// Read timeout, stream lease ended or a dropped connection: reconnect from our cursor
			if (call.isCanceled())
			{
				return true;
			}
			throw e;
		}
		finally
		{
			activeStream = null;
		}
		// After an error the player has seen, the turn is over; otherwise the server closed the stream cleanly
		// mid-turn (lease renewal): reconnect
		return turn.failed;
	}

	private static String describeActions(JsonObject data)
	{
		JsonElement actions = data.get("actions");
		if (actions != null && actions.isJsonArray())
		{
			StringBuilder names = new StringBuilder();
			for (JsonElement a : (JsonArray) actions)
			{
				if (!a.isJsonObject())
				{
					continue;
				}
				String name = firstString(a.getAsJsonObject(), "toolName", "name");
				if (name != null)
				{
					// connection tools arrive as "osrs__get_gear"
					if (name.equals("connection_search"))
					{
						name = "finding account tools";
					}
					name = name.replaceFirst("^osrs__", "").replace('_', ' ');
					if (names.length() > 0)
					{
						names.append(", ");
					}
					names.append(name);
				}
			}
			if (names.length() > 0)
			{
				return names.toString();
			}
		}
		return "looking something up";
	}

	private static String firstString(JsonObject o, String... keys)
	{
		for (String k : keys)
		{
			if (o.has(k) && o.get(k).isJsonPrimitive())
			{
				return o.get(k).getAsString();
			}
		}
		return null;
	}

	private static String string(JsonObject o, String key)
	{
		JsonElement e = o.get(key);
		return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
	}

	private JsonObject postJson(String path, Object body) throws IOException
	{
		Request request = authed(url(path)).post(RequestBody.create(JSON, gson.toJson(body))).build();
		try (Response response = http.newCall(request).execute())
		{
			String text = bodyText(response);
			if (!response.isSuccessful())
			{
				log.warn("Squire chat HTTP {}: {}", response.code(), text);
				throw new HttpError(response.code(), text);
			}
			return gson.fromJson(text, JsonObject.class);
		}
	}

	private Request.Builder authed(HttpUrl url)
	{
		Request.Builder b = new Request.Builder().url(url)
			.header("Authorization", "Bearer " + token.get().trim())
			.header("X-Squire-Model", model.get());
		String hash = account.get();
		if (hash != null)
		{
			b.header("X-Squire-Account", hash);
		}
		return b;
	}

	private HttpUrl url(String path)
	{
		HttpUrl base = HttpUrl.parse(endpoint.get().trim());
		if (base == null)
		{
			throw new IllegalStateException("The server URL isn't valid. Check Advanced settings.");
		}
		return base.newBuilder().addPathSegments(path).build();
	}

	private static String bodyText(Response response) throws IOException
	{
		ResponseBody body = response.body();
		return body == null ? "" : body.string();
	}

	static class HttpError extends IOException
	{
		final int status;
		final String body;

		HttpError(int status, String body)
		{
			super(PlayerCopy.chatHttpError(status, body));
			this.status = status;
			this.body = body == null ? "" : body;
		}
	}
}
