package ru.spark108.teamevents.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiConsumer;

/** Shared LemonTab-style roster for the team and invitation screens. */
final class PlayerRoster {
    private final LemonTabRanks ranks = new LemonTabRanks();
    private int offset, maxOffset, rankRevision;

    static final class Member {
        final String id, name, role;

        Member(String id, String name, String role) {
            this.id = id;
            this.name = name;
            this.role = role;
        }
    }

    private static final class Card {
        final Member member;
        final LemonTabRanks.Rank rank;

        Card(Member member, LemonTabRanks.Rank rank) {
            this.member = member;
            this.rank = rank;
        }
    }

    void reset() {
        offset = 0;
        maxOffset = 0;
    }
    boolean ranksChanged() { return rankRevision != ranks.revision(); }

    void layout(EventScreen screen, List<Member> people, int top, BiConsumer<Member, GuiButton> selected) {
        Minecraft client = Minecraft.getMinecraft();
        rankRevision = ranks.revision();
        List<Card> cards = new ArrayList<>();
        for (Member member : people) cards.add(new Card(member, ranks.rank(client, member.name)));
        cards.sort(Comparator.comparingInt((Card card) -> card.rank.weight).reversed()
                .thenComparing(card -> card.member.name, String.CASE_INSENSITIVE_ORDER));
        List<Card> staff = new ArrayList<>();
        List<Card> players = new ArrayList<>();
        for (Card card : cards) (card.rank.staff ? staff : players).add(card);

        int gap = screen.gap();
        int columns = Math.max(1, Math.min(3, (screen.inner + gap) / (145 + gap)));
        int cardWidth = (screen.inner - (columns - 1) * gap) / columns;
        int cardHeight = Math.max(32, Math.min(80, (cardWidth * 106 + 251) / 502));
        int step = cardHeight + gap;
        int shown = Math.max(1, Math.floorDiv(screen.contentEnd - top - cardHeight, step) + 1);
        int regularRows = (players.size() + columns - 1) / columns;
        int total = regularRows + (staff.isEmpty() ? 0 : 1 + (staff.size() + columns - 1) / columns);
        maxOffset = Math.max(0, total - shown);
        offset = Math.min(offset, maxOffset);
        screen.scrollIndicator(offset, shown, total, top, screen.contentEnd, position -> scrollTo(screen, position));
        for (int line = offset, y = top; line < total && y + cardHeight <= screen.contentEnd; line++, y += step) {
            if (line == regularRows) {
                screen.caption(EventScreen.tr("team_staff"), screen.leftContent(), y + (cardHeight - screen.textHeight()) / 2,
                        screen.inner, EventScreen.ACCENT);
                continue;
            }
            List<Card> group = line < regularRows ? players : staff;
            int row = line < regularRows ? line : line - regularRows - 1;
            for (int col = 0; col < columns && row * columns + col < group.size(); col++) {
                Card card = group.get(row * columns + col);
                Member member = card.member;
                String role = member.role.isEmpty() ? "" : EventScreen.name(member.role);
                screen.memberCard(member.name, role, "LEADER".equals(member.role), card.rank,
                        screen.leftContent() + col * (cardWidth + gap), y, cardWidth, cardHeight,
                        selected == null ? null : anchor -> selected.accept(member, anchor));
            }
        }
    }

    void scroll(EventScreen screen, int lines) {
        scrollTo(screen, offset + lines);
    }

    private void scrollTo(EventScreen screen, int position) {
        int next = Math.max(0, Math.min(maxOffset, position));
        if (next == offset) return;
        offset = next;
        screen.rebuild();
    }
}
