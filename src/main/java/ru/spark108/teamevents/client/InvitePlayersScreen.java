package ru.spark108.teamevents.client;

import ru.spark108.teamevents.network.EventNetwork;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class InvitePlayersScreen extends EventScreen {
    private final EventScreen parent;
    private final Supplier<List<String>> onlineNames;
    private final Consumer<String> invite;
    private final PlayerRoster roster = new PlayerRoster();
    private List<String> shown;
    private int refreshTicks;

    InvitePlayersScreen(EventNetwork network, EventScreen parent, Supplier<List<String>> onlineNames,
                        Consumer<String> invite) {
        super(network);
        this.parent = parent;
        this.onlineNames = onlineNames;
        this.invite = invite;
    }

    @Override protected void start() {}
    @Override protected String heading() { return tr("team_invite_online"); }
    @Override protected int navigationRows() { return 0; }

    @Override
    protected void layout() {
        shown = onlineNames.get();
        List<PlayerRoster.Member> people = new ArrayList<>();
        for (String name : shown) people.add(new PlayerRoster.Member("", name, ""));
        roster.layout(this, people, contentTop, (member, anchor) -> {
            open(parent);
            invite.accept(member.name);
        });
        if (people.isEmpty()) caption(tr("team_no_online_players"), leftContent(), contentTop + 3, inner, MUTED);
        button(tr("back"), leftContent(), footerY(), Math.min(150, inner), () -> open(parent));
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        if (++refreshTicks < 20) return;
        refreshTicks = 0;
        if (!shown.equals(onlineNames.get()) || roster.ranksChanged()) rebuild();
    }

    @Override protected void scroll(int lines) { roster.scroll(this, lines); }
}
