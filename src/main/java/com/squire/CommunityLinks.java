package com.squire;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import net.runelite.client.ui.FontManager;
import net.runelite.client.util.LinkBrowser;

/** Discord and GitHub links for the sidebar: a dismissible invite at the top, and a permanent footer. */
final class CommunityLinks
{
	static final String DISCORD_URL = "https://discord.gg/BJ8ydfP9CT";
	static final String GITHUB_ISSUES_URL = "https://github.com/austinmrobinson/squire-plugin/issues";
	static final String GITHUB_URL = "https://github.com/austinmrobinson/squire-plugin";

	private CommunityLinks()
	{
	}

	/** Small invite at the top of the panel. Dismiss hides it; the footer links stay. */
	static JPanel banner(Runnable onDismiss)
	{
		ChatComponents.Surface card = new ChatComponents.Surface(ChatComponents.CARD_BG, 8, true);
		card.setLayout(new BorderLayout(8, 0));
		card.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 8));

		JPanel text = new JPanel();
		text.setOpaque(false);
		text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
		JLabel title = new JLabel("Help shape Squire — join the Discord");
		title.setFont(FontManager.getRunescapeBoldFont());
		title.setForeground(Color.WHITE);
		title.setAlignmentX(JComponent.LEFT_ALIGNMENT);
		JLabel sub = new JLabel("Join the Discord or open a GitHub issue");
		sub.setFont(FontManager.getRunescapeSmallFont());
		sub.setForeground(ChatComponents.MUTED);
		sub.setAlignmentX(JComponent.LEFT_ALIGNMENT);
		text.add(title);
		text.add(sub);

		JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
		buttons.setOpaque(false);
		buttons.add(link("Discord", DISCORD_URL));
		buttons.add(link("GitHub", GITHUB_ISSUES_URL));
		text.add(Box.createVerticalStrut(4));
		buttons.setAlignmentX(JComponent.LEFT_ALIGNMENT);
		text.add(buttons);

		JLabel dismiss = new JLabel("×");
		dismiss.setFont(FontManager.getRunescapeBoldFont());
		dismiss.setForeground(ChatComponents.MUTED);
		dismiss.setToolTipText("Dismiss");
		dismiss.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		dismiss.addMouseListener(new MouseAdapter()
		{
			@Override
			public void mouseReleased(MouseEvent e)
			{
				if (javax.swing.SwingUtilities.isLeftMouseButton(e))
				{
					onDismiss.run();
				}
			}

			@Override
			public void mouseEntered(MouseEvent e)
			{
				dismiss.setForeground(Color.WHITE);
			}

			@Override
			public void mouseExited(MouseEvent e)
			{
				dismiss.setForeground(ChatComponents.MUTED);
			}
		});

		card.add(text, BorderLayout.CENTER);
		card.add(dismiss, BorderLayout.EAST);
		JPanel wrap = new JPanel(new BorderLayout());
		wrap.setOpaque(false);
		wrap.setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
		wrap.add(card);
		return wrap;
	}

	/** Permanent Discord and GitHub links under the panel. */
	static JPanel footer()
	{
		JPanel row = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 2));
		row.setOpaque(false);
		row.add(link("Discord", DISCORD_URL));
		JLabel dot = new JLabel("·");
		dot.setFont(FontManager.getRunescapeSmallFont());
		dot.setForeground(ChatComponents.MUTED);
		row.add(dot);
		row.add(link("GitHub", GITHUB_URL));
		row.setPreferredSize(new Dimension(10, 22));
		return row;
	}

	private static JLabel link(String text, String url)
	{
		JLabel label = new JLabel(text);
		label.setFont(FontManager.getRunescapeSmallFont());
		label.setForeground(ChatComponents.ACCENT.brighter());
		label.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		label.setToolTipText(url);
		label.addMouseListener(new MouseAdapter()
		{
			@Override
			public void mouseReleased(MouseEvent e)
			{
				if (javax.swing.SwingUtilities.isLeftMouseButton(e))
				{
					LinkBrowser.browse(url);
				}
			}

			@Override
			public void mouseEntered(MouseEvent e)
			{
				label.setForeground(Color.WHITE);
			}

			@Override
			public void mouseExited(MouseEvent e)
			{
				label.setForeground(ChatComponents.ACCENT.brighter());
			}
		});
		return label;
	}
}
