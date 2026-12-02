package ru.spark108.teamevents.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiPlayerInfo;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.util.EnumChatFormatting;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static ru.spark108.teamevents.network.ViewData.array;
import static ru.spark108.teamevents.network.ViewData.flag;
import static ru.spark108.teamevents.network.ViewData.number;
import static ru.spark108.teamevents.network.ViewData.object;
import static ru.spark108.teamevents.network.ViewData.teamLeaderName;
import static ru.spark108.teamevents.network.ViewData.text;
import static ru.spark108.teamevents.network.ViewData.with;

final class Dashboard extends EventScreen {
    private enum Tab {
        LIST("challenges", Route.LIST), TEAM("my_team", Route.TEAM),
        HISTORY("history", Route.HISTORY), REWARDS("rewards", Route.REWARDS), ADMIN("manage", Route.ADMIN_LIST);

        final String label;
        final Route route;

        Tab(String label, Route route) {
            this.label = label;
            this.route = route;
        }
    }

    private static final Tab[] PLAYER_TABS = {Tab.LIST, Tab.TEAM, Tab.REWARDS};
    private static final String[] PLAYER_FILTERS = {"ALL", "AVAILABLE", "COMPLETED", "TEAM", "INDIVIDUAL"};
    private static final String[] ADMIN_FILTERS = {"ALL", "AVAILABLE", "COMPLETED", "TEAM", "INDIVIDUAL",
            "SCHEDULED", "FINISHED"};
    private static final long SEARCH_DELAY = TimeUnit.MILLISECONDS.toNanos(200);
    private Tab tab;
    private final boolean admin;
    private final String[] filters;
    private JsonObject data = new JsonObject();
    private JsonObject detail;
    private JsonObject standings;
    private JsonObject selectedResult;
    private Route adminView;
    private EventScreen adminViewParent;
    private boolean rewardConflictsOnly;
    private String adminFocus = "";
    private String challengeId = "";
    private String selectedTeam = "";
    private String search = "";
    private int page, filter, offset, lastRequestedSize;
    private long receiptPlace, refreshAfter, searchAfter;
    private GuiTextField searchBox;
    private GuiTextField primary, secondary;
    private Form form;
    private boolean refreshPending;
    private boolean teamHistory;
    private final PlayerRoster teamRoster = new PlayerRoster();
    private final ChallengeDetails challengeDetails = new ChallengeDetails(this);
    private int standingsRequestedSize;
    private int rankCheck;

    private static final class Form {
        final String title;
        final String[] fields;
        final String[] values;
        final Consumer<String[]> action;

        Form(String title, String[] fields, Consumer<String[]> action) {
            this.title = title;
            this.fields = fields;
            this.action = action;
            this.values = new String[fields.length];
            java.util.Arrays.fill(this.values, "");
        }
    }

    Dashboard(EventNetwork network, boolean admin, boolean management) {
        super(network);
        this.admin = admin;
        filters = admin ? ADMIN_FILTERS : PLAYER_FILTERS;
        tab = admin && management ? Tab.ADMIN : Tab.LIST;
    }

    @Override protected void start() { refreshPending = false; refresh(); }

    @Override
    public void updateScreen() {
        super.updateScreen();
        if (refreshAfter != 0 && System.currentTimeMillis() >= refreshAfter) {
            refreshAfter = 0;
            refreshPending = true;
        }
        if (searchBox != null && searchAfter != 0 && !busy() && System.nanoTime() - searchAfter >= 0) {
            refreshPending = true;
        }
        if (refreshPending && !busy() && !confirming() && form == null && selectedResult == null) {
            refreshPending = false;
            refresh();
        }
        if (detail != null && !busy() && !confirming() && standingsRequestedSize != challengeDetails.standingsSize(detail)) {
            loadStandings(standingsOffset());
        }
        if (tab == Tab.TEAM && !teamHistory && form == null && !confirming()
                && ++rankCheck % 20 == 0 && teamRoster.ranksChanged()) rebuild();
    }

    @Override void invalidated() { refreshPending = true; }

    @Override
    protected String heading() {
        if (form != null) return form.title;
        if (detail != null) {
            JsonObject challenge = object(detail, "challenge");
            return text(challenge, "title", challengeId);
        }
        if (selectedResult != null) return text(selectedResult, "title", tr("result_detail"));
        if (tab == Tab.TEAM && teamHistory) return tr("team_history");
        if (adminView == Route.ADMIN_REWARD_LIST) return tr(rewardConflictsOnly ? "reward_conflicts" : "pending_rewards");
        if (adminView != null) return tr(adminView == Route.ADMIN_RESULTS ? "results"
                : adminView == Route.ADMIN_AUDIT ? "audit" : adminView == Route.ADMIN_OPERATIONS ? "operations" : "inspect");
        return "TeamEvents  /  " + tr(tab.label);
    }

    @Override
    protected void remember() {
        if (form == null || primary == null) return;
        form.values[0] = primary.getText();
        if (secondary != null) form.values[1] = secondary.getText();
    }

    @Override
    protected void layout() {
        if (lastRequestedSize > 0 && lastRequestedSize != pageSize() && form == null && detail == null
                && selectedResult == null && tab != Tab.TEAM) refreshPending = true;
        GuiTextField previousSearch = searchBox;
        searchBox = null;
        primary = null;
        secondary = null;
        tabs();
        if (form != null) { formLayout(); return; }
        if (detail != null) { challengeLayout(); return; }
        if (selectedResult != null) { resultLayout(); return; }
        if (adminView != null) { adminViewLayout(); return; }
        switch (tab) {
            case LIST: listLayout(previousSearch); break;
            case TEAM: teamLayout(); break;
            case HISTORY: historyLayout(); break;
            case REWARDS: rewardsLayout(); break;
            case ADMIN: adminLayout(); break;
            default: break;
        }
    }

    private void tabs() {
        Tab[] visible = admin ? Tab.values() : PLAYER_TABS;
        int count = visible.length;
        String[] labels = new String[count];
        int[] preferredWidths = new int[count];
        int preferredTotal = 0;
        for (int i = 0; i < count; i++) {
            labels[i] = tr(visible[i].label);
            preferredWidths[i] = fontRendererObj.getStringWidth(labels[i]) + 8;
            preferredTotal += preferredWidths[i];
        }
        int available = inner - (count - 1) * gap();
        int x = leftContent();
        for (int i = 0; i < count; i++) {
            Tab target = visible[i];
            int buttonWidth = available >= preferredTotal
                    ? preferredWidths[i] + (available - preferredTotal) / count
                    : available * preferredWidths[i] / preferredTotal;
            if (i == count - 1) buttonWidth = rightContent() - x;
            navigationTab(labels[i], x, navigationY(), buttonWidth, target == tab, () -> selectTab(target));
            x += buttonWidth + gap();
        }
    }

    private void selectTab(Tab target) {
        remember();
        tab = target;
        form = null;
        detail = null;
        standings = null;
        selectedResult = null;
        adminView = null;
        adminViewParent = null;
        rewardConflictsOnly = false;
        adminFocus = "";
        teamHistory = false;
        teamRoster.reset();
        challengeDetails.reset();
        page = 0;
        offset = 0;
        data = new JsonObject();
        clearBanner();
        rebuild();
        refresh();
    }

    private void refresh() {
        if (detail != null) {
            openChallenge(challengeId);
            return;
        }
        Route route = adminView == null ? tab.route : adminView;
        if (route == Route.LIST && searchAfter != 0) {
            page = 0;
            offset = 0;
            searchAfter = 0;
        }
        String query = search;
        JsonObject options = new JsonObject();
        options.addProperty("page", page);
        lastRequestedSize = pageSize();
        options.addProperty("size", lastRequestedSize);
        if (route == Route.TEAM) {
            options = teamOptions();
        } else if (route == Route.LIST) {
            options.addProperty("query", query);
            options.addProperty("filter", filters[filter]);
            if (!selectedTeam.isEmpty()) options.addProperty("teamId", selectedTeam);
        } else if (route == Route.ADMIN_RESULTS) {
            options.addProperty("id", adminFocus);
        } else if (route == Route.ADMIN_INSPECT) {
            options.addProperty("player", adminFocus);
        } else if (route == Route.ADMIN_REWARD_LIST && rewardConflictsOnly) {
            options.addProperty("conflictsOnly", true);
        }
        request(route, options, response -> {
            if (!EventNetwork.success(response) || route == Route.LIST && !query.equals(search)) return;
            if (route != Route.TEAM || !text(object(data, "team"), "id", "")
                    .equals(text(object(response, "team"), "id", ""))) {
                offset = 0;
                teamRoster.reset();
            }
            data = response;
            page = (int) number(response, "page", page);
            refreshAfter = 0;
            for (JsonElement entry : array(response, "items")) trackPeriodEnd(object(entry));
            rebuild();
        });
    }

    private void trackPeriodEnd(JsonObject event) {
        long end = number(event, "endsAt", 0);
        if (end > System.currentTimeMillis() && (refreshAfter == 0 || end < refreshAfter)) refreshAfter = end;
    }

    private int pageSize() {
        int available = rowBottom() - rowStart() - rowHeight();
        return Math.max(1, Math.min(20, Math.floorDiv(available, rowStep()) + 1));
    }

    private int rowStart() {
        if (tab == Tab.LIST) return contentTop + fieldOffset() + buttonStep();
        if (tab == Tab.ADMIN) return contentTop + (adminView == null ? 2 : 1) * buttonStep();
        return contentTop;
    }

    private int rowBottom() { return contentEnd; }
    private void listLayout(GuiTextField previousSearch) {
        int filterWidth = Math.min(inner / 2, Math.max(150, inner / 3));
        int searchWidth = inner - gap() - filterWidth;
        int controlY = contentTop + fieldOffset();
        caption(tr("search"), leftContent(), contentTop, searchWidth, MUTED);
        searchBox = input(search, leftContent(), controlY + (buttonHeight() - fieldHeight()) / 2, searchWidth, 100);
        if (previousSearch != null) {
            searchBox.setFocused(previousSearch.isFocused());
            searchBox.setCursorPosition(previousSearch.getCursorPosition());
            searchBox.setSelectionPos(previousSearch.getSelectionEnd());
        }
        button(tr("filter", label(filters[filter])), rightContent() - filterWidth, controlY, filterWidth, () -> {
            filter = (filter + 1) % filters.length;
            page = 0;
            rebuild();
            refresh();
        });
        int y = rowStart();
        for (JsonElement entry : array(data, "items")) {
            if (y + rowHeight() > rowBottom()) break;
            JsonObject item = object(entry);
            String id = text(item, "id", "");
            String title = text(item, "title", id);
            long places = number(item, "places", 0);
            String subtitle = join(name(text(item, "type", "")), name(text(item, "period", "")),
                    placesLabel(number(item, "occupied", 0), places), timeRemaining(number(item, "endsAt", 0)));
            row(title, subtitle, text(item, "icon", ""), preview(item), y, () -> openChallenge(id));
            y += rowStep();
        }
        emptyIfNeeded(y);
        pagination();
    }

    @Override
    protected boolean enter() {
        if (form == null || primary == null || !primary.isFocused() && (secondary == null || !secondary.isFocused())) return false;
        remember();
        form.action.accept(form.values.clone());
        return true;
    }

    @Override
    protected void keyTyped(char character, int code) {
        if (!confirming() && searchBox != null && searchBox.textboxKeyTyped(character, code)) {
            String value = searchBox.getText();
            if (!value.equals(search)) {
                search = value;
                searchAfter = System.nanoTime() + SEARCH_DELAY;
            }
            return;
        }
        super.keyTyped(character, code);
    }

    private void openChallenge(String id) {
        JsonObject options = teamOptions();
        options.addProperty("id", id);
        request(Route.INFO, options, response -> {
            if (!EventNetwork.success(response)) {
                if ("challenge_not_found".equals(text(response, "code", ""))) closeChallenge();
                return;
            }
            boolean newChallenge = detail == null || !id.equals(challengeId);
            if (newChallenge || !text(response, "periodId", "").equals(text(detail, "periodId", ""))) {
                challengeDetails.reset();
                standings = null;
                receiptPlace = 0;
            }
            challengeId = id;
            detail = response;
            refreshAfter = 0;
            trackPeriodEnd(response);
            rebuild();
            loadStandings(standingsOffset());
        });
    }

    private long standingsOffset() {
        return standings == null ? 0 : number(standings, "offset", 0);
    }

    private void loadStandings(long offset) {
        JsonObject options = with("id", challengeId);
        standingsRequestedSize = challengeDetails.standingsSize(detail);
        options.addProperty("size", standingsRequestedSize);
        options.addProperty("offset", offset);
        request(Route.CHALLENGE_STANDINGS, options, response -> {
            if ("challenge_not_found".equals(text(response, "code", ""))) {
                closeChallenge();
                return;
            }
            if (EventNetwork.success(response)
                    && !text(detail, "periodId", "").equals(text(response, "periodId", ""))) {
                standings = null;
                refreshPending = true;
                return;
            }
            standings = response;
            rebuild();
        });
    }

    private void changeStandingsPage(int direction) {
        if (standings == null || busy()) return;
        long offset = standingsOffset();
        if (direction < 0 && offset == 0 || direction > 0 && !flag(standings, "more", false)) return;
        loadStandings(Math.max(0, offset + direction * number(standings, "size", standingsRequestedSize)));
    }

    private void challengeLayout() {
        boolean choose = array(detail, "choices").size() > 1;
        boolean needsTeam = choose && selectedTeam.isEmpty();
        challengeDetails.layout(detail, standings, receiptPlace, needsTeam, this::changeStandingsPage);
        int cell = choose ? (inner - 8) / 3 : (inner - 4) / 2;
        button(tr("back"), leftContent(), footerY(), cell, this::closeChallenge);
        if (choose) button(tr("choose_team"), leftContent() + cell + 4, footerY(), cell,
                () -> chooseTeam(array(detail, "choices")));
        boolean ready = flag(detail, "eligible", false) && !needsTeam;
        filledAccent(button(tr("submit"), rightContent() - cell, footerY(), cell,
                ready ? () -> ask(tr("submit_confirm"), this::submitChallenge) : null));
    }

    private void closeChallenge() {
        detail = null;
        standings = null;
        challengeId = "";
        challengeDetails.reset();
        rebuild();
        refreshPending = true;
    }

    private void submitChallenge() {
        JsonObject options = teamOptions();
        options.addProperty("id", challengeId);
        request(Route.SUBMIT, options, response -> {
            if (EventNetwork.success(response)) {
                receiptPlace = number(response, "place", 0);
                detail.addProperty("eligible", false);
                detail.addProperty("reason", "participant_locked");
                refreshPending = true;
                rebuild();
                result("submitted", true);
            }
        });
    }

    private void teamLayout() {
        JsonObject team = object(data, "team");
        String source = text(team, "source", "");
        if (source.isEmpty()) return;
        if (teamHistory) {
            teamHistoryLayout();
            return;
        }
        boolean localTeam = "STANDALONE".equals(source);
        boolean hasTeam = localTeam || "SKYBLOCK".equals(source);
        boolean leader = hasTeam && teamLeader(team);
        JsonArray invitations = array(data, "invites");
        JsonArray choices = array(data, "choices");
        if (hasTeam) {
            List<PlayerRoster.Member> roster = new ArrayList<>();
            for (JsonElement entry : array(team, "members")) {
                JsonObject member = object(entry);
                String id = text(member, "id", "");
                roster.add(new PlayerRoster.Member(id, text(member, "name", id), text(member, "role", "MEMBER")));
            }
            String title = join(teamDisplayName(team, ""), tr("team_member_count", roster.size()));
            caption(title, leftContent(), contentTop, inner, INK);
            teamRoster.layout(this, roster, contentTop + lineHeight(),
                    leader ? (member, anchor) -> manageMember(member, anchor, localTeam) : null);
        } else {
            emptyTeamLayout(flag(data, "localMembership", true));
        }

        Map<String, Runnable> actions = new LinkedHashMap<>();
        if (leader && localTeam) {
            actions.put(tr("invite_action"), () -> open(new InvitePlayersScreen(network, this,
                    this::onlineInviteNames, name -> {
                        JsonObject options = with("player", name);
                        options.addProperty("onlineOnly", true);
                        mutate(Route.INVITE, options);
                    })));
        }
        if (invitations.size() > 0) {
            actions.put(tr("team_invitations", invitations.size()), () -> chooseInvite(invitations));
        }
        if (choices.size() > 1) actions.put(tr("choose_team"), () -> chooseTeam(choices));
        if (array(data, "history").size() > 0) actions.put(tr("team_history"), () -> showTeamHistory(true));
        if (leader && localTeam) actions.put(tr("disband"), () ->
                confirmed(Route.DISBAND, new JsonObject(), tr("disband_confirm"), this::finishMutation));
        if (!leader && localTeam) actions.put(tr("leave"), () ->
                ask(tr("leave_confirm"), () -> mutate(Route.LEAVE, new JsonObject())));
        drawTeamActions(actions);
    }

    private void emptyTeamLayout(boolean canCreate) {
        List<String> lines = wrap(tr(canCreate ? "team_empty_prompt" : "team_none"), inner - 2 * gap());
        int textBlockHeight = textHeight() + (lines.size() - 1) * lineHeight();
        int centerY = (contentTop + contentEnd) / 2;
        int textTop = canCreate ? centerY - buttonHeight() / 2 - 2 * gap() - textBlockHeight
                : centerY - textBlockHeight / 2;
        textTop = Math.max(contentTop, textTop);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int width = textWidth(line);
            caption(line, leftContent() + (inner - width) / 2, textTop + i * lineHeight(), width, INK);
        }
        if (canCreate) {
            String label = tr("team_create");
            int width = Math.min(inner, Math.max(150, textWidth(label) + 2 * gap()));
            button(label, leftContent() + (inner - width) / 2, textTop + textBlockHeight + 2 * gap(), width,
                    () -> mutate(Route.CREATE_TEAM, new JsonObject()));
        }
    }

    private boolean teamLeader(JsonObject team) {
        String leader = text(team, "leader", "");
        String viewer = text(data, "viewerId", "");
        if (!viewer.isEmpty()) return viewer.equals(leader);
        // Older servers omit the viewing player ID. The server still authorizes each operation.
        if (mc.thePlayer == null || leader.isEmpty()) return false;
        for (JsonElement entry : array(team, "members")) {
            JsonObject member = object(entry);
            if (leader.equals(text(member, "id", ""))) {
                return mc.thePlayer.getCommandSenderName().equalsIgnoreCase(text(member, "name", ""));
            }
        }
        return false;
    }

    private void manageMember(PlayerRoster.Member member, GuiButton anchor, boolean localTeam) {
        Map<String, Runnable> actions = new LinkedHashMap<>();
        actions.put(tr("select_submitter"), () -> nominate(Route.SELECT, "select_submitter", member.id));
        actions.put(tr("select_recipient"), () -> nominate(Route.RECIPIENT, "select_recipient", member.id));
        if (localTeam && !"LEADER".equals(member.role)) {
            actions.put(tr("transfer"), () -> ask(tr("team_transfer_confirm", member.name),
                    () -> mutate(Route.TRANSFER, with("player", member.id))));
            actions.put(tr("kick"), () -> ask(tr("team_kick_confirm", member.name),
                    () -> mutate(Route.KICK, with("player", member.id))));
        }
        showDropdown(anchor, actions);
    }

    private void nominate(Route route, String title, String player) {
        beginForm(tr(title), new String[]{"challenge_id"}, values -> {
            JsonObject options = teamOptions();
            options.addProperty("id", values[0]);
            options.addProperty("player", player);
            mutate(route, options);
        });
    }

    private void showTeamHistory(boolean visible) {
        teamHistory = visible;
        offset = 0;
        rebuild();
    }

    private void teamHistoryLayout() {
        List<String> lines = new ArrayList<>();
        for (JsonElement entry : array(data, "history")) {
            JsonObject change = object(entry);
            lines.add(join(date(number(change, "at", 0)), name(text(change, "action", "")),
                    text(change, "details", ""), text(change, "playerId", "")));
        }
        displayLines(lines, contentTop, contentEnd);
        button(tr("back"), leftContent(), footerY(), Math.min(110, inner), () -> showTeamHistory(false));
    }

    private void drawTeamActions(Map<String, Runnable> actions) {
        if (actions.isEmpty()) return;
        int width = Math.min(150, (inner - (actions.size() - 1) * gap()) / actions.size());
        int x = leftContent();
        for (Map.Entry<String, Runnable> action : actions.entrySet()) {
            button(action.getKey(), x, footerY(), width, action.getValue());
            x += width + gap();
        }
    }

    private void chooseTeamAction(String title, Map<String, Runnable> actions) {
        JsonArray choices = new JsonArray();
        for (String action : actions.keySet()) choices.add(with("name", action));
        open(new ChoiceScreen(network, this, title, choices,
                choice -> actions.get(text(choice, "name", "")).run()));
    }

    private void chooseTeam(JsonArray choices) {
        JsonArray options = new JsonArray();
        for (JsonElement entry : choices) {
            JsonObject team = object(entry);
            JsonObject choice = with("name", teamDisplayName(team, ""));
            choice.addProperty("id", text(team, "id", ""));
            options.add(choice);
        }
        open(new ChoiceScreen(network, this, tr("choose_team"), options, choice -> {
            selectedTeam = text(choice, "id", "");
            refreshPending = true;
        }));
    }

    private void chooseInvite(JsonArray invitations) {
        JsonArray choices = new JsonArray();
        for (JsonElement entry : invitations) {
            JsonObject invite = object(entry);
            JsonObject choice = with("name", teamDisplayName(invite, ""));
            choice.addProperty("teamId", text(invite, "teamId", text(invite, "id", "")));
            choices.add(choice);
        }
        open(new ChoiceScreen(network, this, tr("team_invitations", choices.size()), choices, invite -> {
            JsonObject options = with("teamId", text(invite, "teamId", ""));
            Map<String, Runnable> actions = new LinkedHashMap<>();
            actions.put(tr("accept"), () -> mutate(Route.ACCEPT, options));
            actions.put(tr("decline"), () -> mutate(Route.DECLINE, options));
            chooseTeamAction(text(invite, "name", ""), actions);
        }));
    }

    private List<String> onlineInviteNames() {
        NetHandlerPlayClient connection = mc.getNetHandler();
        if (connection == null || mc.thePlayer == null) return java.util.Collections.emptyList();
        Set<String> teammates = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        teammates.add(mc.thePlayer.getCommandSenderName());
        for (JsonElement entry : array(object(data, "team"), "members")) {
            teammates.add(text(object(entry), "name", ""));
        }
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Object entry : connection.playerInfoList) {
            String name = EnumChatFormatting.getTextWithoutFormattingCodes(((GuiPlayerInfo) entry).name);
            if (name != null && !name.isEmpty() && !teammates.contains(name)) names.add(name);
        }
        return new ArrayList<>(names);
    }

    private JsonObject teamOptions() {
        return selectedTeam.isEmpty() ? new JsonObject() : with("teamId", selectedTeam);
    }

    private void historyLayout() {
        resultRows(rowStart());
        pagination();
    }

    private void resultRows(int y) {
        for (JsonElement entry : array(data, "items")) {
            if (y + rowHeight() > rowBottom()) break;
            JsonObject row = object(entry);
            JsonObject team = object(row, "team");
            String title = tr("ranking_row", number(row, "place", 0), text(row, "title", teamDisplayName(row, text(row, "id", ""))));
            String subtitle = join(text(row, "submitter", ""), teamDisplayName(team, ""), date(number(row, "at", 0)),
                    text(row, "count", ""), tr("points", number(row, "points", 0)));
            row(title, subtitle, "", y, () -> readResult(row));
            y += rowStep();
        }
        emptyIfNeeded(y);
    }

    private void readResult(JsonObject row) {
        String id = text(row, "submissionId", "");
        if (id.isEmpty()) {
            selectedResult = row;
            offset = 0;
            rebuild();
            return;
        }
        request(Route.HISTORY_DETAILS, with("submissionId", id), response -> {
            if (!EventNetwork.success(response)) return;
            selectedResult = object(response, "result");
            if (selectedResult.entrySet().isEmpty()) selectedResult = row;
            offset = 0;
            rebuild();
        });
    }

    private void resultLayout() {
        JsonObject row = selectedResult;
        List<String> lines = new ArrayList<>();
        lines.add(tr("next_place", number(row, "place", 0)));
        lines.add(tr("period", text(row, "period", "")));
        lines.add(tr("submitted_at", date(number(row, "at", 0))));
        lines.add(tr("submitted_by", text(row, "submitter", text(row, "name", ""))));
        lines.add(tr("points", number(row, "points", 0)));
        JsonObject team = object(row, "team");
        if (team.has("name")) lines.add(teamDisplayName(team, ""));
        for (JsonElement entry : array(team, "members")) {
            JsonObject member = object(entry);
            lines.add("• " + text(member, "name", text(member, "id", "")) + "  •  " + name(text(member, "role", "MEMBER")));
        }
        if (flag(row, "disqualified", false)) lines.add(tr("disqualified"));
        for (JsonElement entry : array(row, "rewards")) {
            JsonObject reward = object(entry);
            lines.add(tr("prize", rewardLabel(reward)));
        }
        displayLines(lines, contentTop, contentEnd);
        int half = (inner - 4) / 2;
        button(tr("back"), leftContent(), footerY(), half, () -> {
            selectedResult = null;
            offset = 0;
            rebuild();
        });
        String id = text(row, "submissionId", "");
        if ((adminView == Route.ADMIN_RESULTS || adminView == Route.ADMIN_INSPECT)
                && !id.isEmpty() && !flag(row, "disqualified", false)) {
            button(tr("disqualify"), leftContent() + half + 4, footerY(), half,
                    () -> confirmed(Route.ADMIN_DISQUALIFY, with("submissionId", id),
                            tr("disqualify_confirm"), this::finishMutation));
        }
    }

    private void rewardsLayout() {
        int y = rowStart();
        for (JsonElement entry : array(data, "items")) {
            if (y + rowHeight() > rowBottom()) break;
            JsonObject reward = object(entry);
            long id = number(reward, "id", 0);
            String state = text(reward, "status", "");
            String title = "#" + id + "  •  " + name(text(reward, "type", "")) + "  × " + number(reward, "amount", 0);
            String reason = text(reward, "reason", "");
            String subtitle = join(name(state), text(reward, "eventId", ""), reason.isEmpty() ? "" :
                    resultText(reason));
            row(title, subtitle, text(reward, "item", ""), y, "PENDING".equals(state) && id > 0
                    ? () -> mutate(Route.CLAIM, withNumber("id", id)) : null);
            y += rowStep();
        }
        emptyIfNeeded(y);
        pagination();
    }

    private void adminLayout() {
        int third = (inner - 6) / 3;
        button(tr("create"), leftContent(), contentTop, third,
                () -> open(new ChallengeEditor(network, this, "", true)));
        button(tr("import"), leftContent() + third + 3, contentTop, third,
                () -> singleField(Route.ADMIN_IMPORT, "import", "challenge_id", "id"));
        button(tr("operations"), leftContent() + (third + 3) * 2, contentTop, third,
                () -> showAdmin(Route.ADMIN_OPERATIONS, ""));
        button(tr("audit"), leftContent(), contentTop + buttonStep(), third, () -> showAdmin(Route.ADMIN_AUDIT, ""));
        button(tr("inspect"), leftContent() + third + 3, contentTop + buttonStep(), third,
                () -> beginForm(tr("inspect"), new String[]{"player"}, values -> showAdmin(Route.ADMIN_INSPECT, values[0])));
        button(tr("tools"), leftContent() + (third + 3) * 2, contentTop + buttonStep(), third,
                () -> open(new AdminTools(network, this)));
        int y = rowStart();
        for (JsonElement entry : array(data, "items")) {
            if (y + rowHeight() > rowBottom()) break;
            JsonObject row = object(entry);
            String id = text(row, "id", "");
            String status = text(row, "status", "ACTIVE");
            boolean muted = !"ACTIVE".equals(status) && !"FULL".equals(status);
            row(text(row, "title", id), join(id, name(text(row, "type", ""))), text(row, "icon", ""), "", y, muted,
                    () -> open(new ChallengeEditor(network, this, id, false)));
            y += rowStep();
        }
        emptyIfNeeded(y);
        pagination();
    }

    private void showAdmin(Route route, String focus) {
        prepareAdmin(route, focus);
        rebuild();
    }

    Dashboard challengeResults(String id, ChallengeEditor editor) {
        return adminScreen(Route.ADMIN_RESULTS, id, editor);
    }

    Dashboard rewardQueue(AdminTools tools, boolean conflictsOnly) {
        Dashboard screen = adminScreen(Route.ADMIN_REWARD_LIST, "", tools);
        screen.rewardConflictsOnly = conflictsOnly;
        return screen;
    }

    private Dashboard adminScreen(Route route, String focus, EventScreen origin) {
        Dashboard screen = new Dashboard(network, admin, true);
        screen.prepareAdmin(route, focus);
        screen.adminViewParent = origin;
        return screen;
    }

    private void prepareAdmin(Route route, String focus) {
        tab = Tab.ADMIN;
        form = null;
        selectedResult = null;
        adminFocus = focus;
        adminView = route;
        adminViewParent = null;
        rewardConflictsOnly = false;
        page = 0;
        offset = 0;
        data = new JsonObject();
        refreshPending = true;
    }
    private void adminViewLayout() {
        int y = rowStart();
        button(tr("back"), leftContent(), contentTop, Math.min(110, inner / 2), () -> {
            if (adminViewParent == null) selectTab(Tab.ADMIN);
            else open(adminViewParent);
        });
        if (adminView == Route.ADMIN_RESULTS || adminView == Route.ADMIN_INSPECT) {
            if (adminView == Route.ADMIN_INSPECT && array(data, "locks").size() > 0) {
                button(tr("inspect_locks"), rightContent() - inner / 2, contentTop, inner / 2,
                        () -> showLocks());
            }
            resultRows(y);
        } else if (adminView == Route.ADMIN_REWARD_LIST) {
            for (JsonElement entry : array(data, "items")) {
                if (y + rowHeight() > rowBottom()) break;
                JsonObject reward = object(entry);
                long id = number(reward, "id", 0);
                String subtitle = join(name(text(reward, "status", "")), text(reward, "eventTitle", text(reward, "eventId", "")),
                        text(reward, "playerName", ""));
                row("#" + id + "  " + rewardLabel(reward), subtitle, text(reward, "item", ""), y,
                        () -> open(new RewardReview(network, this, id)));
                y += rowStep();
            }
            emptyIfNeeded(y);
        } else {
            for (JsonElement entry : array(data, "items")) {
                if (y + rowHeight() > rowBottom()) break;
                JsonObject row = object(entry);
                String id = text(row, "operation", text(row, "id", ""));
                String subtitle = join(name(text(row, "status", text(row, "state", ""))), text(row, "eventId", text(row, "target", "")), text(row, "actor", ""),
                        date(number(row, "at", number(row, "createdAt", 0))));
                String title = text(row, "action", id);
                row(title, subtitle, "", y, adminView == Route.ADMIN_OPERATIONS && id.length() == 36 && "REVIEW_REQUIRED".equals(text(row, "status", ""))
                        ? () -> confirmed(Route.ADMIN_RESOLVE, with("operation", id), tr("resolve_confirm"), this::finishMutation)
                        : null);
                y += rowStep();
            }
            emptyIfNeeded(y);
        }
        pagination();
    }

    private void showLocks() {
        JsonArray locks = new JsonArray();
        for (JsonElement entry : array(data, "locks")) {
            JsonObject lock = object(entry);
            JsonObject label = with("name", join(text(lock, "id", ""), text(lock, "period", ""),
                    text(lock, "submissionId", "")));
            locks.add(label);
        }
        open(new ChoiceScreen(network, this, tr("inspect_locks"), locks, choice -> {}));
    }

    private void singleField(Route route, String title, String label, String key) {
        beginForm(tr(title), new String[]{label}, values -> mutate(route, with(key, values[0])));
    }

    private void beginForm(String title, String[] labels, Consumer<String[]> submit) {
        form = new Form(title, labels, submit);
        clearBanner();
        rebuild();
    }

    private void formLayout() {
        int y = contentTop;
        for (int i = 0; i < form.fields.length; i++) {
            caption(tr(form.fields[i]), leftContent(), y, inner, MUTED);
            GuiTextField box = input(form.values[i], leftContent(), y + fieldOffset(), inner, 120);
            if (i == 0) primary = box;
            else secondary = box;
            y += fieldStep();
        }
        if (primary != null) primary.setFocused(true);
        int half = (inner - 4) / 2;
        button(tr("cancel"), leftContent(), footerY(), half, () -> {
            form = null;
            rebuild();
        });
        accent(button(tr("apply"), leftContent() + half + 4, footerY(), half, () -> {
            remember();
            form.action.accept(form.values.clone());
        }));
    }

    private void mutate(Route route, JsonObject options) {
        request(route, options, this::finishMutation);
    }

    private void finishMutation(JsonObject response) {
        if (!EventNetwork.success(response)) return;
        form = null;
        selectedResult = null;
        offset = 0;
        teamRoster.reset();
        result(text(response, "code", "ok"), true);
        refreshPending = true;
        rebuild();
    }

    private void row(String title, String subtitle, String item, int y, Runnable operation) {
        row(title, subtitle, item, "", y, operation);
    }

    private void row(String title, String subtitle, String item, String reward, int y, Runnable operation) {
        row(title, subtitle, item, reward, y, false, operation);
    }

    private void row(String title, String subtitle, String item, String reward, int y, boolean muted, Runnable operation) {
        int itemSpace = item.isEmpty() ? 0 : iconSize() + gap() + 6;
        rowButton(title, subtitle, reward, leftContent() + itemSpace, y, inner - itemSpace, muted, operation);
        if (!item.isEmpty()) icon(item, 0, leftContent() + 3, y + (rowHeight() - iconSize()) / 2, muted);
    }

    private void emptyIfNeeded(int y) {
        if (array(data, "items").size() == 0 && !busy()) caption(tr("empty"), leftContent(), y + 3, inner, MUTED);
    }

    private void pagination() {
        int y = footerY();
        int third = (inner - 6) / 3;
        button(tr("previous_page"), leftContent(), y, third, page > 0 ? () -> changePage(-1) : null);
        String label = tr("page", page + 1);
        int labelWidth = Math.min(third, fontRendererObj.getStringWidth(label));
        caption(label, leftContent() + (inner - labelWidth) / 2, y + (buttonHeight() - textHeight()) / 2, labelWidth, MUTED);
        button(tr("next_page"), leftContent() + (third + 3) * 2, y, third, flag(data, "more", false) ? () -> changePage(1) : null);
    }

    private void changePage(int change) {
        remember();
        page += change;
        refresh();
    }

    @Override
    protected void scroll(int lines, int x, int y) {
        if (detail != null) {
            if (challengeDetails.isOverStandings(x, y)) changeStandingsPage(lines);
            else challengeDetails.scroll(lines);
        } else if (tab == Tab.TEAM && !teamHistory && form == null) {
            teamRoster.scroll(this, lines);
        } else if (selectedResult != null || tab == Tab.TEAM && form == null) {
            offset = Math.max(0, offset + lines);
            rebuild();
        } else if (form == null && (lines < 0 && page > 0 || lines > 0 && flag(data, "more", false))) {
            changePage(lines);
        }
    }

    private void displayLines(List<String> lines, int top, int end) {
        int shown = Math.max(1, (end - top) / lineHeight());
        offset = Math.min(offset, Math.max(0, lines.size() - shown));
        scrollIndicator(offset, shown, lines.size(), top, end, this::scrollTextTo);
        for (int i = 0; i < shown && offset + i < lines.size(); i++) {
            caption(lines.get(offset + i), leftContent(), top + i * lineHeight(), inner - 4, i == 0 ? ACCENT : INK);
        }
    }

    private void scrollTextTo(int position) {
        if (offset == position) return;
        offset = position;
        rebuild();
    }

    private static String preview(JsonObject data) {
        List<String> prizes = new ArrayList<>();
        for (JsonElement entry : array(data, "rewards")) {
            if (prizes.size() >= 3) break;
            prizes.add(rewardLabel(object(entry)));
        }
        return String.join(", ", prizes);
    }

    static String rewardLabel(JsonObject reward) {
        String type = text(reward, "type", "");
        String label = "CURRENCY".equals(type) ? text(reward, "currency", name(type))
                : "ITEM".equals(type) ? text(reward, "item", name(type)) : name(type);
        return number(reward, "amount", 0) + " " + label;
    }

    private static String label(String filter) {
        return tr("filter_" + filter.toLowerCase(Locale.ROOT));
    }

    private static String join(String... values) {
        List<String> nonEmpty = new ArrayList<>();
        for (String value : values) if (!value.isEmpty()) nonEmpty.add(value);
        return String.join("  •  ", nonEmpty);
    }

    static String teamDisplayName(JsonObject team, String fallback) {
        String leader = teamLeaderName(team);
        if (!leader.isEmpty() && !"SOLO".equals(text(team, "source", ""))) return tr("team_display_name", leader);
        return text(team, "name", fallback);
    }

    private static String date(long at) {
        return at > 0 ? DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(at)) : "—";
    }

    private static String placesLabel(long occupied, long limit) {
        return limit == 0 ? tr("progress_unlimited", occupied) : tr("progress", occupied, limit);
    }

    private static String timeRemaining(long until) {
        long left = until - System.currentTimeMillis();
        if (until <= 0 || left <= 0) return "";
        long minutes = Math.max(1, left / 60000);
        return minutes >= 60 ? tr("time_hours", minutes / 60, minutes % 60) : tr("time_minutes", minutes);
    }

    static JsonObject withNumber(String key, long value) {
        JsonObject result = new JsonObject();
        result.addProperty(key, value);
        return result;
    }
}
