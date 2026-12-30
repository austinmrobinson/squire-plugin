package com.squire;

import static com.squire.Ui.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.squire.ActivityCharts.Part;
import com.squire.ChatComponents.Align;
import com.squire.ChatComponents.Bubble;
import com.squire.ChatComponents.MessageList;
import com.squire.ChatComponents.Surface;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;

/**
 * Now: who you are in one line, then what's happening. During a session, the run or activity in progress with its
 * count, pace, loot and run times; between sessions, a short briefing on the last one. Then questions worth asking
 * now (things Squire noticed changed, as prompts that start a chat), the plan, and today at a glance. Everything else
 * is in the menu beside the composer.
 */
class HomeView extends JPanel
{
	/** What Home's cards do. */
	interface Actions
	{
		void openProgress();

		void openActivity();

		/** What was gained over a day, week, month or year. */
		void openGained();

		void openChat();

		/** Open a conversation from the history. */
		void openChat(String id);

		/** The list of all conversations. */
		void openChats();

		/** Open the chat and start a new conversation with this message. */
		void startChat(String message);

		/** Open the chat with a fresh, empty conversation. */
		void newChat();

		void openSettings();

		/** The player's plan. */
		void openPlan();

		/** The Set up page, until setup is done. */
		void openSetup();

		/** The profile and avatar. */
		void openProfile();
	}

	private static final long REFRESH_AFTER_MS = SyncPolicy.HOME_STALE_MS;
	private static final String[] FALLBACK_PROMPTS = {
		"What should I work on next?", "What's my best gear for each style?", "Make me some money",
	};

	private final AccountApi api;
	private final ProgressView progress;
	private final Actions actions;
	private final ChatSessions sessions;
	/** Conversation starters for what the player is doing right now (see Scenarios); may be empty. */
	private final Supplier<List<Scenarios.Prompt>> livePrompts;
	private final MessageList list = new MessageList(null, 0);
	// The plan lives on its own page; Home shows a card for it and owns its data
	private final PlanView plan;
	private JsonObject overview;
	private String overviewError;
	private JsonObject today;
	/** The session in progress or a briefing on the last one (api/now), and the prompts (api/now/prompts). */
	private JsonObject now;
	private JsonArray noticed;
	/** Prompts the player has already asked, so they don't come back. */
	private final java.util.Set<String> asked = new java.util.HashSet<>();
	private java.awt.image.BufferedImage chathead;
	private long lastFetch;
	/** After a 404 that isn't "no account yet", keep using the five old Home reads for this session. */
	private boolean sidebarMissing;
	private boolean fetching;
	private boolean fetchAgain;

	HomeView(AccountApi api, ProgressView progress, Actions actions, ChatSessions sessions, Supplier<List<Scenarios.Prompt>> livePrompts)
	{
		this.api = api;
		this.progress = progress;
		this.actions = actions;
		this.sessions = sessions;
		this.livePrompts = livePrompts;
		this.plan = new PlanView(api);
		plan.setActions(actions::startChat, () ->
		{
			if (isShowing())
			{
				render();
			}
		});
		// Keep the chat card current (a chat finishing, a new one) while Home is on screen
		sessions.addListener(this::chatMaybeChanged);
		setOpaque(false);

		// Cards sit straight on the panel background; 1px in so their dark outline shows.
		// The bottom leaves room to scroll the last card clear of the floating composer.
		list.setBorder(BorderFactory.createEmptyBorder(1, 1, FloatingAsk.CLEARANCE, 1));
		JScrollPane scroll = new JScrollPane(list);
		scroll.setOpaque(false);
		scroll.getViewport().setOpaque(false);
		scroll.setBorder(BorderFactory.createEmptyBorder());
		scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
		// The sidebar floats its "Ask anything..." composer over the cards
		setLayout(new BorderLayout());
		add(scroll);
		render();
	}

	/** Called when Home is shown: redraw if the chat card changed meanwhile. The sidebar fetches when the panel is open. */
	void onShown()
	{
		if (!chatCardKey().equals(renderedChatKey))
		{
			render();
		}
	}

	boolean stale()
	{
		return System.currentTimeMillis() - lastFetch > REFRESH_AFTER_MS;
	}

	/** Refetch Home: one /api/sidebar read when the server has it, otherwise the five older endpoints. */
	void refresh()
	{
		if (fetching)
		{
			fetchAgain = true;
			return;
		}
		fetching = true;
		lastFetch = System.currentTimeMillis();
		if (sidebarMissing)
		{
			refreshSeparately();
			return;
		}
		api.sidebar(result -> SwingUtilities.invokeLater(() ->
		{
			if (SyncPolicy.combinedSidebar(result.json))
			{
				applySidebar(result.json);
				fetchFinished();
			}
			else if (SyncPolicy.sidebarEndpointMissing(result.status, result.error))
			{
				sidebarMissing = true;
				refreshSeparately();
			}
			else
			{
				overview = result.json;
				overviewError = result.error;
				lastFetch = 0;
				progress.showMessage(result.error);
				render();
				fetchFinished();
			}
		}));
	}

	/** Older servers have no /api/sidebar: keep the five Home reads those plugins already make. */
	private void refreshSeparately()
	{
		api.overview(result -> SwingUtilities.invokeLater(() ->
		{
			overview = result.json;
			overviewError = result.error;
			if (result.json != null)
			{
				progress.show(result.json);
			}
			else
			{
				lastFetch = 0;
				progress.showMessage(result.error);
			}
			render();
			fetchFinished();
		}));
		api.activity("day", 0, result -> SwingUtilities.invokeLater(() ->
		{
			today = result.json;
			render();
		}));
		api.now(result -> SwingUtilities.invokeLater(() ->
		{
			now = result.json;
			render();
		}));
		api.nowPrompts(result -> SwingUtilities.invokeLater(() ->
		{
			noticed = result.json != null && result.json.has("prompts") ? result.json.getAsJsonArray("prompts") : null;
			render();
		}));
		plan.refresh();
	}

	private void fetchFinished()
	{
		fetching = false;
		if (fetchAgain)
		{
			fetchAgain = false;
			refresh();
		}
	}

	/** Apply a /api/sidebar reply: the same shapes as the five separate Home endpoints. */
	private void applySidebar(JsonObject body)
	{
		overview = body.has("overview") && body.get("overview").isJsonObject() ? body.getAsJsonObject("overview") : null;
		overviewError = overview == null ? "Couldn't read the server's reply." : null;
		if (overview != null)
		{
			progress.show(overview);
		}
		else
		{
			lastFetch = 0;
			progress.showMessage(overviewError);
		}
		today = body.has("activity") && body.get("activity").isJsonObject() ? body.getAsJsonObject("activity") : today;
		now = body.has("now") && body.get("now").isJsonObject() ? body.getAsJsonObject("now") : now;
		JsonObject prompts = body.has("prompts") && body.get("prompts").isJsonObject() ? body.getAsJsonObject("prompts") : null;
		noticed = prompts != null && prompts.has("prompts") ? prompts.getAsJsonArray("prompts") : null;
		if (body.has("plan") && body.get("plan").isJsonObject())
		{
			plan.show(body.getAsJsonObject("plan"), null);
		}
		else
		{
			plan.refresh();
		}
		render();
	}

	PlanView planView()
	{
		return plan;
	}

	/** For previews: show this data without fetching. */
	void show(JsonObject overview, JsonObject today)
	{
		this.overview = overview;
		this.today = today;
		render();
	}

	/** For previews: the Now data and prompts. */
	void showNow(JsonObject now, JsonArray prompts)
	{
		this.now = now;
		this.noticed = prompts;
		render();
	}

	/** What the chat card shows besides the overview; Home only rebuilds when this changed. */
	private String chatCardKey()
	{
		StringBuilder key = new StringBuilder();
		List<ChatSessions.Chat> chats = sessions.chats();
		for (ChatSessions.Chat c : chats.subList(0, Math.min(RECENT_CHATS, chats.size())))
		{
			key.append(c.id).append(c.title).append(c.running()).append(c.unread).append('|');
		}
		for (Scenarios.Prompt p : livePrompts.get())
		{
			key.append(p.title).append('|');
		}
		return key.toString();
	}

	/** Rebuild the page if the chat card would change and Home is showing (sessions or live prompts changed). */
	void chatMaybeChanged()
	{
		if (isShowing() && !chatCardKey().equals(renderedChatKey))
		{
			render();
		}
	}

	private static final int RECENT_CHATS = 2;
	private static final int CHAT_CARD_ROWS = 4;

	private String renderedChatKey = "";
	private boolean setupPending;

	/** Offer "Finish setting up" at the top of Home (after Finish later, until the Set up page is done). */
	void setSetupPending(boolean pending)
	{
		if (setupPending != pending)
		{
			setupPending = pending;
			render();
		}
	}

	private void render()
	{
		renderedChatKey = chatCardKey();
		list.removeAll();
		list.add(ChatComponents.place(profileCard(), Align.FILL, 0));
		if (setupPending)
		{
			Surface setup = listCard();
			setup.add(listRow(SvgIcon.load("sync", 16, WelcomeView.ICON), "Finish setting up",
				new JLabel(SvgIcon.load("chevron-right", 16, null)), actions::openSetup));
			list.add(ChatComponents.place(setup, Align.FILL, 4));
		}
		JComponent current = nowCard();
		if (current != null)
		{
			list.add(ChatComponents.place(current, Align.FILL, 4));
		}
		for (JComponent prompt : promptCards())
		{
			list.add(ChatComponents.place(prompt, Align.FILL, 4));
		}
		list.add(ChatComponents.place(planCard(), Align.FILL, 4));
		list.add(ChatComponents.place(todayCard(), Align.FILL, 4));
		list.revalidate();
		list.repaint();
	}

	/** The player's chathead, drawn by the plugin from the game's models (null until logged in). */
	void setChathead(java.awt.image.BufferedImage image)
	{
		chathead = image;
		render();
	}

	// ---- Cards

	/** Who this is, in one line: chathead, name with the account badge, combat level and rank. Opens the profile. */
	private JComponent profileCard()
	{
		Portrait portrait = new Portrait(chathead, 1);
		JLabel name;
		JLabel sub;
		if (overview == null)
		{
			name = bold(overviewError == null ? "Loading..." : "Your character");
			sub = small(overviewError == null ? " " : "Log in and sync to see your stats");
		}
		else
		{
			name = bold(str(overview, "name"));
			String type = str(overview, "accountType");
			ImageIcon badge = accountBadge(type);
			if (badge != null)
			{
				name.setIcon(badge);
				name.setHorizontalTextPosition(javax.swing.SwingConstants.LEFT);
				name.setIconTextGap(6);
				name.setToolTipText(title(type.replace('_', ' ')));
			}
			JsonObject score = obj(overview, "score");
			JsonObject tier = score == null ? null : obj(score, "tier");
			sub = small("Combat " + fmt(num(overview, "combatLevel")) + (tier != null ? "  ·  " + str(tier, "name") : ""));
		}
		JPanel text = new JPanel();
		text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
		text.setOpaque(false);
		text.add(name);
		text.add(sub);
		JPanel row = new JPanel(new BorderLayout(10, 0));
		row.setOpaque(false);
		row.setBorder(BorderFactory.createEmptyBorder(8, 8, 6, 8));
		row.add(portrait, BorderLayout.WEST);
		JPanel centred = new JPanel(new GridBagLayout());
		centred.setOpaque(false);
		GridBagConstraints gbc = new GridBagConstraints();
		gbc.weightx = 1;
		gbc.fill = GridBagConstraints.HORIZONTAL;
		centred.add(text, gbc);
		row.add(centred, BorderLayout.CENTER);
		row.setToolTipText("Your profile and avatar");
		clickableRow(row, actions::openProfile);
		return row;
	}

	/**
	 * What's happening: the session in progress (its run or activity, count, pace, loot and run times), or between
	 * sessions a short briefing on the last one. Null before anything's been played.
	 */
	private JComponent nowCard()
	{
		if (now == null)
		{
			return null;
		}
		JsonObject live = obj(now, "live");
		if (live != null)
		{
			Surface c = homeCard();
			JLabel name = bold(str(live, "name"));
			JLabel tag = small("Live");
			tag.setForeground(Tokens.COLOR_STATUS_DONE);
			c.add(row(name, tag));
			c.add(Box.createVerticalStrut(8));
			JPanel stats = new JPanel(new java.awt.GridLayout(1, 3, 8, 0));
			stats.setOpaque(false);
			String unit = "runs".equals(str(live, "unit")) ? "runs" : "kills";
			double count = num(live, "count");
			stats.add(stat(count > 0 ? fmt(count) : duration(num(live, "minutes")), count > 0 ? unit : "played"));
			stats.add(stat(live.has("perHour") && !live.get("perHour").isJsonNull() ? oneDecimal(num(live, "perHour")) + "/hr" : "-", "pace"));
			stats.add(stat(num(live, "loot") > 0 ? shortNumber(num(live, "loot")) : "-", "loot"));
			stats.setAlignmentX(LEFT_ALIGNMENT);
			stats.setMaximumSize(new Dimension(Integer.MAX_VALUE, stats.getPreferredSize().height));
			c.add(stats);
			List<String> times = new ArrayList<>();
			if (live.has("lastSeconds") && !live.get("lastSeconds").isJsonNull())
			{
				times.add("Last " + clock(num(live, "lastSeconds")));
			}
			if (live.has("bestSeconds") && !live.get("bestSeconds").isJsonNull())
			{
				times.add("best " + clock(num(live, "bestSeconds")));
			}
			if (!times.isEmpty())
			{
				c.add(Box.createVerticalStrut(6));
				c.add(row(small(String.join("  ·  ", times)), null));
			}
			Ui.clickable(c, actions::openActivity);
			return c;
		}
		String briefing = str(now, "briefing");
		if (briefing.isEmpty())
		{
			return null;
		}
		Surface c = homeCard();
		c.add(row(small("Last session"), null));
		c.add(Box.createVerticalStrut(4));
		c.add(wrapped(briefing, ColorScheme.LIGHT_GRAY_COLOR));
		Ui.clickable(c, actions::openActivity);
		return c;
	}

	/** Wrapped text sized to the page's width (a card's inner width), so it lays out right the first time. */
	private JComponent wrapped(String markdown, Color color)
	{
		Bubble b = new Bubble(null, color, false, false, new java.awt.Insets(0, 0, 0, 0));
		b.setHtml(MarkdownLite.toHtml(markdown));
		JPanel wrap = new JPanel(new BorderLayout())
		{
			@Override
			public Dimension getPreferredSize()
			{
				// The list's width less the card's padding (12 each side) and outline
				int w = (list.getWidth() > 0 ? list.getWidth() : SquireSidebar.DEFAULT_WIDTH - 8) - 28;
				return new Dimension(w, b.heightForWidth(Math.max(40, w)));
			}
		};
		wrap.setOpaque(false);
		wrap.add(b, BorderLayout.CENTER);
		wrap.setAlignmentX(LEFT_ALIGNMENT);
		return wrap;
	}

	/** What the composer says on Now: about the run in progress, or anything. */
	String placeholder()
	{
		return now != null && obj(now, "live") != null ? "Ask about this run..." : "Ask anything...";
	}

	private static String clock(double seconds)
	{
		int s = (int) Math.round(seconds);
		return String.format("%d:%02d", s / 60, s % 60);
	}

	/**
	 * Questions worth asking now: what Squire noticed changed (an upgrade within reach, a drop you're dry on, a level
	 * that unlocked something), each with why underneath. Tapping one starts the chat; asked ones don't come back.
	 */
	private List<JComponent> promptCards()
	{
		List<JComponent> out = new ArrayList<>();
		List<String[]> prompts = new ArrayList<>(); // id, question, why, what to send
		if (noticed != null)
		{
			for (JsonElement e : noticed)
			{
				JsonObject p = e.getAsJsonObject();
				prompts.add(new String[]{str(p, "id"), str(p, "question"), str(p, "why"), str(p, "question")});
			}
		}
		// What the player is doing this moment (a level just gained, a drop, a fight), from the game itself
		for (Scenarios.Prompt p : livePrompts.get())
		{
			prompts.add(new String[]{"live:" + p.title, p.title, "Just now", p.prompt});
		}
		for (String[] p : prompts)
		{
			String id = p[0];
			if (asked.contains(id) || out.size() >= MAX_PROMPTS)
			{
				continue;
			}
			Surface c = homeCard();
			c.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 12));
			JLabel q = text(p[1], Color.WHITE);
			q.setIcon(SvgIcon.load("new-chat", 16, ChatComponents.ACCENT.brighter()));
			q.setIconTextGap(8);
			JLabel why = small(p[2]);
			why.setBorder(BorderFactory.createEmptyBorder(0, 24, 0, 0));
			c.add(row(q, null));
			c.add(row(why, null));
			Ui.clickable(c, () ->
			{
				asked.add(id);
				actions.startChat(p[3]);
				render();
			});
			out.add(c);
		}
		return out;
	}

	private static final int MAX_PROMPTS = 3;

	/** Today at a glance: time and XP. Opens Activity. */
	private JComponent todayCard()
	{
		Surface c = listCard();
		double total = today == null ? 0 : num(today, "totalMinutes");
		double xpToday = today == null ? 0 : num(today, "totalXp");
		String value = today == null ? "Loading..." : total > 0 ? duration(total) + (xpToday > 0 ? "  ·  +" + shortNumber(xpToday) + " XP" : "") : "Nothing yet";
		c.add(listRow(SvgIcon.load("progress", 16, null), "Today", text(value, ColorScheme.LIGHT_GRAY_COLOR), actions::openActivity));
		return c;
	}

	/** The in-game account badge (RuneLite ships these with its Hiscore plugin); null for normal accounts. */
	private static ImageIcon accountBadge(String type)
	{
		String file = type.contains("hardcore") ? "hardcore_ironman.png" : type.contains("ultimate") ? "ultimate_ironman.png" : type.contains("ironman") ? "ironman.png" : null;
		if (file == null)
		{
			return null;
		}
		try (java.io.InputStream in = HomeView.class.getResourceAsStream("/net/runelite/client/plugins/hiscore/" + file))
		{
			return in == null ? null : new ImageIcon(javax.imageio.ImageIO.read(in));
		}
		catch (java.io.IOException e)
		{
			return null;
		}
	}

	private static JComponent stat(String value, String label)
	{
		JPanel p = new JPanel();
		p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
		p.setOpaque(false);
		p.add(bold(value));
		p.add(small(label));
		return p;
	}

	/**
	 * The chathead in a round pixel frame, like a medallion: a gold ring with a dark outline, lit from the top left,
	 * and small studs at the compass points. The Squire icon until the chathead is ready.
	 */
	private static final class Portrait extends JComponent
	{
		/** The frame is drawn at half resolution (one art pixel = 2 screen pixels) and scaled up without smoothing. */
		private static final int ART = 38;
		private final int SCALE, SIZE;
		private static final java.awt.Color OUTLINE = new java.awt.Color(0x14100A);
		private static final java.awt.Color GOLD = new java.awt.Color(0xB39457);
		private static final java.awt.Color GOLD_LIGHT = new java.awt.Color(0xE3C47F);
		private static final java.awt.Color GOLD_DARK = new java.awt.Color(0x6F5A33);
		private static final java.awt.image.BufferedImage FRAME = frame();
		/** Radius (in art pixels) of the window the chathead shows through. */
		private static final double HOLE = 14.5;
		private final java.awt.image.BufferedImage image;

		Portrait(java.awt.image.BufferedImage image, int scale)
		{
			this.SCALE = scale;
			this.SIZE = ART * scale;
			this.image = image;
			setPreferredSize(new Dimension(SIZE, SIZE));
			setMaximumSize(new Dimension(SIZE, SIZE));
			setToolTipText(image == null ? "Your chathead appears once you're logged in" : null);
		}

		private static java.awt.image.BufferedImage frame()
		{
			java.awt.image.BufferedImage f = new java.awt.image.BufferedImage(ART, ART, java.awt.image.BufferedImage.TYPE_INT_ARGB);
			double c = (ART - 1) / 2.0;
			for (int y = 0; y < ART; y++)
			{
				for (int x = 0; x < ART; x++)
				{
					double dx = x - c, dy = y - c, d = Math.sqrt(dx * dx + dy * dy);
					java.awt.Color col = null;
					if (d >= HOLE - 1 && d < HOLE)
					{
						col = OUTLINE; // inner edge
					}
					else if (d >= HOLE && d < HOLE + 3)
					{
						// The band: lit from the top left, shaded bottom right, with a darker middle groove
						double light = -(dx + dy) / d;
						col = d >= HOLE + 1 && d < HOLE + 2 ? GOLD_DARK : light > 0.45 ? GOLD_LIGHT : light < -0.45 ? GOLD_DARK : GOLD;
					}
					else if (d >= HOLE + 3 && d < HOLE + 4)
					{
						col = OUTLINE; // outer edge
					}
					if (col != null)
					{
						f.setRGB(x, y, col.getRGB());
					}
				}
			}
			// Studs at north, east, south and west: a small outlined diamond sitting on the band
			int mid = ART / 2 - 1, r = (int) Math.round(HOLE + 1.5);
			int[][] at = {{mid, (int) (c - r)}, {(int) (c + r), mid}, {mid, (int) (c + r)}, {(int) (c - r), mid}};
			for (int[] p : at)
			{
				for (int oy = -2; oy <= 3; oy++)
				{
					for (int ox = -2; ox <= 3; ox++)
					{
						int m = Math.abs(ox * 2 - 1) + Math.abs(oy * 2 - 1); // diamond distance around the 2x2 centre
						int px = p[0] + ox, py = p[1] + oy;
						if (px < 0 || py < 0 || px >= ART || py >= ART || m > 6)
						{
							continue;
						}
						f.setRGB(px, py, (m > 4 ? OUTLINE : m > 2 ? GOLD : GOLD_LIGHT).getRGB());
					}
				}
			}
			return f;
		}

		@Override
		protected void paintComponent(Graphics g)
		{
			java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
			double hole = HOLE * SCALE, cx = SIZE / 2.0;
			java.awt.geom.Ellipse2D window = new java.awt.geom.Ellipse2D.Double(cx - hole, cx - hole, hole * 2, hole * 2);
			g2.setColor(ChatComponents.BASE_BG);
			g2.fill(window);
			if (image != null)
			{
				g2.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
				java.awt.Shape clip = g2.getClip();
				g2.clip(window);
				int s = (int) Math.round(hole * 2);
				g2.drawImage(image, (int) (cx - hole), (int) (cx - hole), s, s, null);
				g2.setClip(clip);
			}
			else
			{
				java.awt.image.BufferedImage icon = SquireIcon.create(28);
				g2.drawImage(icon, (SIZE - icon.getWidth()) / 2, (SIZE - icon.getHeight()) / 2, null);
			}
			// The frame on top, scaled up pixel for pixel
			g2.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
			g2.drawImage(FRAME, 0, 0, SIZE, SIZE, null);
			g2.dispose();
		}
	}

	/** The plan's current checkpoint and what's left on it; or an invitation to make one. */
	private JComponent planCard()
	{
		Surface c = homeCard();
		c.setBorder(BorderFactory.createEmptyBorder(10, 12, 12, 12));
		JsonObject p = plan.plan();
		if (p == null)
		{
			c.add(header("Plan", null));
			c.add(Box.createVerticalStrut(8));
			c.add(row(text(plan.loaded() ? "No plan yet" : "Loading...", ChatComponents.MUTED), null));
			if (plan.loaded())
			{
				c.add(row(small("Make one with Squire, or start from the guide"), null));
				Ui.clickable(c, actions::openPlan);
			}
			return c;
		}
		int completed = (int) num(p, "completed"), total = (int) num(p, "total");
		c.add(header("Plan", completed + " of " + total));
		c.add(Box.createVerticalStrut(10));
		JsonElement cur = p.get("current");
		if (cur == null || cur.isJsonNull())
		{
			c.add(row(bold(str(p, "title")), null));
			c.add(row(text("All done. Ask Squire what's next.", PlanView.DONE), null));
			Ui.clickable(c, actions::openPlan);
			return c;
		}
		JsonObject cp = p.getAsJsonArray("checkpoints").get(cur.getAsInt()).getAsJsonObject();
		JPanel top = new JPanel(new BorderLayout(10, 0));
		top.setOpaque(false);
		top.add(new PlanNode(cp), BorderLayout.WEST);
		JPanel words = new JPanel();
		words.setOpaque(false);
		words.setLayout(new BoxLayout(words, BoxLayout.Y_AXIS));
		JLabel name = bold(str(cp, "title"));
		name.setAlignmentX(LEFT_ALIGNMENT);
		words.add(name);
		JLabel pct = small("Next up · " + Math.round(num(cp, "progress") * 100) + "%");
		pct.setAlignmentX(LEFT_ALIGNMENT);
		words.add(pct);
		words.add(Box.createVerticalStrut(4));
		PlanView.Bar bar = new PlanView.Bar(num(cp, "progress"), ChatComponents.ACCENT);
		bar.setAlignmentX(LEFT_ALIGNMENT);
		bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 6));
		words.add(bar);
		top.add(words, BorderLayout.CENTER);
		top.setAlignmentX(LEFT_ALIGNMENT);
		top.setMaximumSize(new Dimension(Integer.MAX_VALUE, top.getPreferredSize().height));
		c.add(top);
		// The next couple of things to do on it
		int shown = 0;
		for (JsonElement e : cp.getAsJsonArray("goals"))
		{
			JsonObject g = e.getAsJsonObject();
			if (shown < 2 && !g.get("met").getAsBoolean())
			{
				c.add(Box.createVerticalStrut(4));
				c.add(row(text("· " + str(g, "label"), ChatComponents.MUTED), null));
				shown++;
			}
		}
		for (JsonElement e : cp.getAsJsonArray("steps"))
		{
			JsonObject st = e.getAsJsonObject();
			if (shown < 2 && !st.get("done").getAsBoolean())
			{
				c.add(Box.createVerticalStrut(4));
				c.add(row(text("· " + str(st, "text"), ChatComponents.MUTED), null));
				shown++;
			}
		}
		Ui.clickable(c, actions::openPlan);
		return c;
	}

	/** A checkpoint's item in a small pixel frame, as on the plan's rail. */
	private static final class PlanNode extends JComponent
	{
		private final int itemId;

		PlanNode(JsonObject cp)
		{
			JsonElement icon = cp.get("icon");
			int id = -1;
			if (icon != null && icon.isJsonObject() && icon.getAsJsonObject().has("id") && !icon.getAsJsonObject().get("id").isJsonNull())
			{
				id = icon.getAsJsonObject().get("id").getAsInt();
			}
			itemId = id;
			setPreferredSize(new Dimension(36, 36));
		}

		@Override
		protected void paintComponent(java.awt.Graphics g)
		{
			java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
			g2.setColor(ChatComponents.PANEL_BG);
			Pixel.fill(g2, 0, 0, 36, 36, 4);
			g2.setColor(ChatComponents.ACCENT);
			Pixel.draw(g2, 0, 0, 36, 36, 4);
			java.awt.image.BufferedImage img = itemId > 0 ? Crest.itemImage(itemId, this) : null;
			if (img != null)
			{
				g2.drawImage(img, (36 - img.getWidth()) / 2, (36 - img.getHeight()) / 2, null);
			}
			g2.dispose();
		}
	}

	static Color tierColor(JsonObject tier)
	{
		try
		{
			return Color.decode(str(tier, "color"));
		}
		catch (RuntimeException e)
		{
			return ChatComponents.ACCENT;
		}
	}

	/** A Home card whose rows run edge to edge (Activity, Chat). */
	static Surface listCard()
	{
		Surface c = new Surface(ChatComponents.CARD_BG, 8, true);
		c.setLayout(new BoxLayout(c, BoxLayout.Y_AXIS));
		c.setBorder(BorderFactory.createEmptyBorder(1, 1, 1, 1));
		return c;
	}

	/** A full-width 32px row: icon, text, optional value on the right; highlights under the pointer. */
	static JComponent listRow(javax.swing.Icon icon, String text, JComponent right, Runnable onClick)
	{
		Surface r = new Surface(null, 0, false);
		r.setLayout(new BorderLayout(8, 0));
		r.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 12));
		JLabel label = text(text, ColorScheme.LIGHT_GRAY_COLOR);
		label.setIcon(icon);
		label.setIconTextGap(8);
		label.setToolTipText(text);
		r.add(label, BorderLayout.CENTER);
		if (right != null)
		{
			r.add(right, BorderLayout.EAST);
		}
		r.setPreferredSize(new Dimension(100, 32));
		r.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
		r.setAlignmentX(LEFT_ALIGNMENT);
		if (onClick == null)
		{
			return r;
		}
		r.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		MouseAdapter m = new MouseAdapter()
		{
			@Override
			public void mouseReleased(MouseEvent e)
			{
				// On release rather than click: Swing drops a click if the pointer moves a pixel while pressed
				if (!javax.swing.SwingUtilities.isLeftMouseButton(e) || !e.getComponent().contains(e.getPoint()))
				{
					return;
				}
				onClick.run();
			}

			@Override
			public void mouseEntered(MouseEvent e)
			{
				r.setFill(ChatComponents.HOVER_BG);
				label.setForeground(Color.WHITE);
			}

			@Override
			public void mouseExited(MouseEvent e)
			{
				if (!r.contains(SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), r)))
				{
					r.setFill(null);
					label.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
				}
			}
		};
		r.addMouseListener(m);
		label.addMouseListener(m);
		if (right != null)
		{
			right.addMouseListener(m);
		}
		return r;
	}

	/** 1px line between rows, in the raised-surface colour. */
	static JComponent divider()
	{
		JComponent d = new JComponent()
		{
			@Override
			protected void paintComponent(Graphics g)
			{
				g.setColor(ChatComponents.PANEL_BG);
				g.fillRect(0, 0, getWidth(), 1);
			}
		};
		d.setPreferredSize(new Dimension(10, 1));
		d.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
		d.setAlignmentX(LEFT_ALIGNMENT);
		return d;
	}

	/** A 16px icon with a rounded 8px colour square in the middle (an activity's colour). */
	static javax.swing.Icon dotIcon(Color color)
	{
		return new javax.swing.Icon()
		{
			@Override
			public void paintIcon(java.awt.Component comp, Graphics g, int x, int y)
			{
				java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
				g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
				g2.setColor(color);
				Pixel.fill(g2, x + 4, y + 4, 8, 8, 2);
				g2.dispose();
			}

			@Override
			public int getIconWidth()
			{
				return 16;
			}

			@Override
			public int getIconHeight()
			{
				return 16;
			}
		};
	}

	// ---- Pieces

	/** A Home card: the conversation-card colour, rounded, with the framed edge. */
	static Surface homeCard()
	{
		Surface c = new Surface(ChatComponents.CARD_BG, 8, true);
		c.setLayout(new BoxLayout(c, BoxLayout.Y_AXIS));
		c.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
		return c;
	}

	/** Card title on the left; optional muted note and a chevron on the right. */
	static JComponent header(String title, String note)
	{
		JLabel t = bold(title);
		JLabel chevron = new JLabel(SvgIcon.load("chevron-right", 16, null));
		JPanel right = new JPanel(new BorderLayout(4, 0));
		right.setOpaque(false);
		if (note != null)
		{
			right.add(small(note), BorderLayout.CENTER);
		}
		right.add(chevron, BorderLayout.EAST);
		return row(t, right);
	}

	private static void clickableRow(JComponent row, Runnable action)
	{
		row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		MouseAdapter m = new MouseAdapter()
		{
			@Override
			public void mouseReleased(MouseEvent e)
			{
				// On release rather than click: Swing drops a click if the pointer moves a pixel while pressed
				if (!javax.swing.SwingUtilities.isLeftMouseButton(e) || !e.getComponent().contains(e.getPoint()))
				{
					return;
				}
				action.run();
			}
		};
		row.addMouseListener(m);
		for (java.awt.Component child : row.getComponents())
		{
			child.addMouseListener(m);
		}
	}

	/** A borderless row (e.g. "New chat") that highlights under the pointer. */
	private static JComponent plainRow(String text, Runnable onClick)
	{
		Surface s = new Surface(null, 4, false);
		s.setLayout(new BorderLayout());
		s.setBorder(BorderFactory.createEmptyBorder(7, 10, 7, 8));
		JLabel l = text(text, ColorScheme.LIGHT_GRAY_COLOR);
		s.add(l, BorderLayout.CENTER);
		s.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		MouseAdapter m = new MouseAdapter()
		{
			@Override
			public void mouseReleased(MouseEvent e)
			{
				// On release rather than click: Swing drops a click if the pointer moves a pixel while pressed
				if (!javax.swing.SwingUtilities.isLeftMouseButton(e) || !e.getComponent().contains(e.getPoint()))
				{
					return;
				}
				onClick.run();
			}

			@Override
			public void mouseEntered(MouseEvent e)
			{
				s.setFill(ChatComponents.HOVER_BG);
				l.setForeground(Color.WHITE);
			}

			@Override
			public void mouseExited(MouseEvent e)
			{
				if (!s.contains(SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), s)))
				{
					s.setFill(null);
					l.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
				}
			}
		};
		s.addMouseListener(m);
		l.addMouseListener(m);
		s.setAlignmentX(LEFT_ALIGNMENT);
		s.setMaximumSize(new Dimension(Integer.MAX_VALUE, s.getPreferredSize().height));
		return s;
	}

	/** A sunken, full-width conversation starter. */
	private static JComponent starter(String text, Runnable onClick, boolean emphasised)
	{
		Surface s = new Surface(ChatComponents.CARD_BG, 4, true);
		s.setLayout(new BorderLayout(8, 0));
		s.setBorder(BorderFactory.createEmptyBorder(7, 10, 7, 8));
		JLabel l = new JLabel(text);
		l.setFont(FontManager.getRunescapeFont());
		Color rest = emphasised ? Color.WHITE : ColorScheme.LIGHT_GRAY_COLOR;
		l.setForeground(rest);
		l.setToolTipText(text);
		s.add(l, BorderLayout.CENTER);
		s.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		MouseAdapter m = new MouseAdapter()
		{
			@Override
			public void mouseReleased(MouseEvent e)
			{
				// On release rather than click: Swing drops a click if the pointer moves a pixel while pressed
				if (!javax.swing.SwingUtilities.isLeftMouseButton(e) || !e.getComponent().contains(e.getPoint()))
				{
					return;
				}
				onClick.run();
			}

			@Override
			public void mouseEntered(MouseEvent e)
			{
				s.setFill(ChatComponents.HOVER_BG);
				l.setForeground(Color.WHITE);
			}

			@Override
			public void mouseExited(MouseEvent e)
			{
				if (!s.contains(SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), s)))
				{
					s.setFill(ChatComponents.CARD_BG);
					l.setForeground(rest);
				}
			}
		};
		s.addMouseListener(m);
		l.addMouseListener(m);
		s.setAlignmentX(LEFT_ALIGNMENT);
		s.setMaximumSize(new Dimension(Integer.MAX_VALUE, s.getPreferredSize().height));
		return s;
	}

	private static JComponent note(String markdown)
	{
		return note(markdown, ChatComponents.MUTED);
	}

	private static JComponent note(String markdown, Color color)
	{
		Bubble b = new Bubble(null, color, false, false, new java.awt.Insets(0, 0, 0, 0));
		b.setHtml(MarkdownLite.toHtml(markdown));
		JPanel wrap = new JPanel(new BorderLayout())
		{
			@Override
			public Dimension getPreferredSize()
			{
				int w = getParent() == null ? 200 : getParent().getWidth() - 24;
				return new Dimension(w, b.heightForWidth(Math.max(40, w)));
			}
		};
		wrap.setOpaque(false);
		wrap.add(b, BorderLayout.CENTER);
		wrap.setAlignmentX(LEFT_ALIGNMENT);
		return wrap;
	}
}
