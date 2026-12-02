package ru.spark108.teamevents.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.gui.GuiTextField;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import static ru.spark108.teamevents.network.ViewData.array;
import static ru.spark108.teamevents.network.ViewData.flag;
import static ru.spark108.teamevents.network.ViewData.number;
import static ru.spark108.teamevents.network.ViewData.object;
import static ru.spark108.teamevents.network.ViewData.text;
import static ru.spark108.teamevents.network.ViewData.with;

final class Dashboard extends EventScreen {
    private enum Tab {
        LIST("challenges", Route.LIST), TEAM("team", Route.TEAM), TOP("ranking", Route.TOP),
        HISTORY("history", Route.HISTORY), REWARDS("rewards", Route.REWARDS), ADMIN("manage", Route.ADMIN_LIST);

        final String label;
        final Route route;

        Tab(String label, Route route) {
            this.label = label;
            this.route = route;
        }
    }

    private static final String[] FILTERS = {"ALL", "AVAILABLE", "COMPLETED", "TEAM", "INDIVIDUAL",
            "SCHEDULED", "FINISHED"};
    private Tab tab;
    private final boolean admin;
    private JsonObject data = new JsonObject();
    private JsonObject detail;
    private JsonObject selectedResult;
    private Route adminView;
    private String adminFocus = "";
    private String challengeId = "";
    private String selectedTeam = "";
    private String search = "", category = "", rankingId = "", rankingPeriod = "";
    private String rankingScope = "PLAYER", rankingMetric = "COUNT";
    private int page, filter, offset, lastRequestedSize;
    private long receiptPlace, refreshAfter;
    private GuiTextField primary, secondary;
    private Form form;
    private boolean refreshPending;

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
        if (refreshPending && !busy() && !confirming() && form == null && selectedResult == null) {
            refreshPending = false;
            refresh();
        }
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
        if (adminView == Route.ADMIN_REWARD_LIST) return tr("pending_rewards");
        if (adminView != null) return tr(adminView == Route.ADMIN_RESULTS ? "results"
                : adminView == Route.ADMIN_AUDIT ? "audit" : adminView == Route.ADMIN_OPERATIONS ? "operations" : "inspect");
        return "TeamEvents  /  " + tr(tab.label);
    }

    @Override
    protected void remember() {
        if (primary == null) return;
        if (form != null) {
            form.values[0] = primary.getText();
            if (secondary != null) form.values[1] = secondary.getText();
        } else if (tab == Tab.LIST) {
            search = primary.getText();
            category = secondary.getText();
        } else if (tab == Tab.TOP) {
            rankingId = primary.getText().trim();
            rankingPeriod = secondary.getText().trim();
        }
    }

    @Override
    protected void layout() {
        if (lastRequestedSize > 0 && lastRequestedSize != pageSize() && form == null && detail == null
                && selectedResult == null && tab != Tab.TEAM) refreshPending = true;
        primary = null;
        secondary = null;
        tabs();
        if (form != null) { formLayout(); return; }
        if (detail != null) { challengeLayout(); return; }
        if (selectedResult != null) { resultLayout(); return; }
        if (adminView != null) { adminViewLayout(); return; }
        switch (tab) {
            case LIST: listLayout(); break;
            case TEAM: teamLayout(); break;
            case TOP: rankingLayout(); break;
            case HISTORY: historyLayout(); break;
            case REWARDS: rewardsLayout(); break;
            case ADMIN: adminLayout(); break;
            default: break;
        }
    }

    private void tabs() {
        int count = admin ? Tab.values().length : Tab.values().length - 1;
        String[] labels = new String[count];
        int[] preferredWidths = new int[count];
        int preferredTotal = 0;
        for (int i = 0; i < count; i++) {
            labels[i] = tr(Tab.values()[i].label);
            preferredWidths[i] = fontRendererObj.getStringWidth(labels[i]) + 8;
            preferredTotal += preferredWidths[i];
        }
        int available = inner - (count - 1) * gap();
        int x = leftContent();
        for (int i = 0; i < count; i++) {
            Tab target = Tab.values()[i];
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
        selectedResult = null;
        adminView = null;
        adminFocus = "";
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
        JsonObject options = new JsonObject();
        options.addProperty("page", page);
        lastRequestedSize = pageSize();
        options.addProperty("size", lastRequestedSize);
        if (route == Route.TEAM) {
            options = teamOptions();
        } else if (route == Route.LIST) {
            options.addProperty("query", search);
            options.addProperty("category", category);
            options.addProperty("filter", FILTERS[filter]);
            if (!selectedTeam.isEmpty()) options.addProperty("teamId", selectedTeam);
        } else if (route == Route.TOP) {
            if (!rankingId.isEmpty()) options.addProperty("id", rankingId);
            if (!rankingPeriod.isEmpty()) options.addProperty("period", rankingPeriod);
            options.addProperty("scope", rankingScope);
            options.addProperty("metric", rankingMetric);
        } else if (route == Route.ADMIN_RESULTS) {
            options.addProperty("id", adminFocus);
        } else if (route == Route.ADMIN_INSPECT) {
            options.addProperty("player", adminFocus);
        }
        request(route, options, response -> {
            if (!EventNetwork.success(response)) return;
            data = response;
            page = (int) number(response, "page", page);
            offset = 0;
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
        if (tab == Tab.TOP || tab == Tab.LIST) return filterY() + buttonStep();
        if (tab == Tab.ADMIN) return contentTop + (adminView == null ? 2 : 1) * buttonStep();
        return contentTop;
    }

    private int filterY() { return contentTop + fieldStep(); }
    private int rowBottom() { return contentEnd; }
    private void listLayout() {
        int fieldWidth = (inner - 12) / 2;
        caption(tr("search"), leftContent(), contentTop, fieldWidth, MUTED);
        caption(tr("category"), leftContent() + fieldWidth + 10, contentTop, fieldWidth, MUTED);
        primary = input(search, leftContent(), contentTop + fieldOffset(), fieldWidth, 100);
        secondary = input(category, leftContent() + fieldWidth + 10, contentTop + fieldOffset(), fieldWidth, 48);
        int half = (inner - 4) / 2;
        button(tr("filter", label(FILTERS[filter])), leftContent(), filterY(), half, () -> {
            remember();
            filter = (filter + 1) % FILTERS.length;
            page = 0;
            rebuild();
            refresh();
        });
        button(tr("apply"), leftContent() + half + 4, filterY(), half, this::applyFields);
        int y = rowStart();
        for (JsonElement entry : array(data, "items")) {
            if (y + rowHeight() > rowBottom()) break;
            JsonObject item = object(entry);
            String id = text(item, "id", "");
            String title = text(item, "title", id);
            String subtitle = text(item, "category", "");
            long places = number(item, "places", 0);
            subtitle = join(subtitle, name(text(item, "type", "")), name(text(item, "period", "")),
                    name(text(item, "status", "")), placesLabel(number(item, "occupied", 0), places),
                    preview(item), timeRemaining(number(item, "endsAt", 0)));
            row(title, subtitle, text(item, "icon", ""), y, () -> openChallenge(id));
            y += rowStep();
        }
        emptyIfNeeded(y);
        pagination();
    }

    @Override
    protected boolean enter() {
        if (primary == null || !primary.isFocused() && (secondary == null || !secondary.isFocused())) return false;
        if (form != null) {
            remember();
            form.action.accept(form.values.clone());
        } else {
            applyFields();
        }
        return true;
    }

    private void applyFields() {
        remember();
        page = 0;
        offset = 0;
        refresh();
    }

    private void openChallenge(String id) {
        JsonObject options = teamOptions();
        options.addProperty("id", id);
        request(Route.INFO, options, response -> {
            if (!EventNetwork.success(response)) return;
            if (!id.equals(challengeId) || detail == null) {
                offset = 0;
                receiptPlace = 0;
            }
            challengeId = id;
            detail = response;
            trackPeriodEnd(response);
            rebuild();
        });
    }

    private void challengeLayout() {
        JsonObject challenge = object(detail, "challenge");
        List<String> lines = new ArrayList<>();
        long slots = number(challenge, "places", 0);
        if (receiptPlace > 0) lines.add(tr("submitted_place", receiptPlace));
        lines.add(tr("status", name(text(detail, "status", ""))));
        lines.add(placesLabel(number(detail, "occupied", 0), slots));
        lines.add(tr("period", name(text(challenge, "period", ""))) + "  " + timeRemaining(number(detail, "endsAt", 0)));
        paragraph(lines, "", text(challenge, "description", ""));
        paragraph(lines, tr("rules"), text(challenge, "rules", ""));
        JsonObject team = object(detail, "team");
        lines.add(tr("team_name", text(team, "name", "—")));
        lines.add(tr("recipient", name(text(challenge, "recipient", "SUBMITTER"))));
        lines.add(tr("submitter", name(text(challenge, "submitter", "ANY_MEMBER"))));
        lines.add(tr("next_place", number(detail, "nextPlace", 0)));
        String prize = preview(detail);
        if (!prize.isEmpty()) lines.add(tr("prize", prize));
        if (detail.has("hasItems")) lines.add(tr("inventory", tr(flag(detail, "hasItems", false) ? "yes" : "no")));
        List<JsonObject> conditions = new ArrayList<>();
        conditions(array(challenge, "conditions"), conditions);
        String conditionIcon = text(challenge, "icon", "");
        for (JsonObject condition : conditions) {
            String item = text(condition, "item", "");
            if (conditionIcon.isEmpty()) conditionIcon = item;
            lines.add(tr("required_item", number(condition, "count", 1), item)
                    + (flag(condition, "consume", false) ? "  •  " + tr("consumed") : ""));
        }
        if (!flag(detail, "eligible", false)) {
            String reason = text(detail, "reason", "event_unavailable");
            paragraph(lines, tr("unavailable"), resultText(reason));
        }
        headingIcon(conditionIcon, 0);
        displayLines(lines, contentTop, contentEnd);
        boolean choose = array(detail, "choices").size() > 1;
        int cell = choose ? (inner - 8) / 3 : (inner - 4) / 2;
        button(tr("back"), leftContent(), footerY(), cell, () -> {
            detail = null;
            challengeId = "";
            offset = 0;
            rebuild();
        });
        if (choose) button(tr("choose_team"), leftContent() + cell + 4, footerY(), cell,
                () -> chooseTeam(array(detail, "choices")));
        boolean ready = flag(detail, "eligible", false) && (!choose || !selectedTeam.isEmpty());
        accent(button(tr("submit"), rightContent() - cell, footerY(), cell,
                ready ? () -> ask(tr("submit_confirm"), this::submitChallenge) : null));
    }

    private void submitChallenge() {
        JsonObject options = teamOptions();
        options.addProperty("id", challengeId);
        request(Route.SUBMIT, options, response -> {
            if (EventNetwork.success(response)) {
                receiptPlace = number(response, "place", 0);
                detail.addProperty("eligible", false);
                detail.addProperty("reason", "participant_locked");
                rebuild();
                result("submitted", true);
            }
        });
    }

    private void teamLayout() {
        JsonObject team = object(data, "team");
        String source = text(team, "source", "");
        String title = text(team, "name", tr("team_none"));
        List<String> lines = new ArrayList<>();
        if (!source.isEmpty()) lines.add(tr("team_name", title) + "  •  " + name(source));
        for (JsonElement entry : array(team, "members")) {
            JsonObject member = object(entry);
            lines.add("• " + text(member, "name", text(member, "id", "")) + "  •  " + name(text(member, "role", "MEMBER")));
        }
        for (JsonElement entry : array(data, "invites")) {
            JsonObject invitation = object(entry);
            lines.add(tr("invite", text(invitation, "name", ""), text(invitation, "teamId", text(invitation, "id", ""))));
        }
        if (array(data, "history").size() > 0) lines.add(tr("team_history"));
        for (JsonElement entry : array(data, "history")) {
            JsonObject change = object(entry);
            lines.add(join(date(number(change, "at", 0)), name(text(change, "action", "")),
                    text(change, "details", ""), text(change, "playerId", "")));
        }
        for (JsonElement entry : array(data, "choices")) {
            JsonObject choice = object(entry);
            lines.add(tr("team_choice", text(choice, "name", ""), text(choice, "id", "")));
        }
        int toolY = footerY() - 2 * buttonStep();
        displayLines(lines, contentTop, toolY - gap());
        int cell = (inner - 3 * gap()) / 4;
        boolean skyblock = "SKYBLOCK".equals(source);
        boolean standalone = "STANDALONE".equals(source);
        teamButton("create", 0, cell, toolY, !standalone && !skyblock,
                () -> singleField(Route.CREATE_TEAM, "create", "team_name_input", "name"));
        teamButton("rename", 1, cell, toolY, standalone || skyblock,
                () -> singleField(Route.RENAME, "rename", "team_name_input", "name"));
        teamButton("invite_action", 2, cell, toolY, standalone,
                () -> singleField(Route.INVITE, "invite_action", "player", "player"));
        teamButton("choose_team", 3, cell, toolY, array(data, "choices").size() > 0, () -> chooseTeam(array(data, "choices")));
        teamButton("accept", 0, cell, toolY + buttonStep(), array(data, "invites").size() > 0,
                () -> chooseInvite(Route.ACCEPT));
        teamButton("decline", 1, cell, toolY + buttonStep(), array(data, "invites").size() > 0,
                () -> chooseInvite(Route.DECLINE));
        teamButton("kick", 2, cell, toolY + buttonStep(), standalone,
                () -> singleField(Route.KICK, "kick", "player", "player"));
        teamButton("transfer", 3, cell, toolY + buttonStep(), standalone,
                () -> singleField(Route.TRANSFER, "transfer", "player", "player"));
        teamButton("select_submitter", 0, cell, footerY(), standalone || skyblock,
                () -> pairFields(Route.SELECT, "select_submitter", "challenge_id", "id", "player", "player"));
        teamButton("select_recipient", 1, cell, footerY(), standalone || skyblock,
                () -> pairFields(Route.RECIPIENT, "select_recipient", "challenge_id", "id", "player", "player"));
        teamButton("leave", 2, cell, footerY(), standalone,
                () -> ask(tr("leave_confirm"), () -> mutate(Route.LEAVE, new JsonObject())));
        teamButton("disband", 3, cell, footerY(), standalone,
                () -> confirmed(Route.DISBAND, new JsonObject(), tr("disband_confirm"), this::finishMutation));
    }

    private void teamButton(String label, int col, int width, int y, boolean enabled, Runnable action) {
        button(tr(label), leftContent() + col * (width + gap()), y, width, enabled ? action : null);
    }

    private void chooseTeam(JsonArray choices) {
        open(new ChoiceScreen(network, this, tr("choose_team"), choices, choice -> {
            selectedTeam = text(choice, "id", "");
            refreshPending = true;
        }));
    }

    private void chooseInvite(Route route) {
        open(new ChoiceScreen(network, this, tr(route == Route.ACCEPT ? "accept" : "decline"),
                array(data, "invites"), invite -> mutate(route, with("teamId", text(invite, "teamId", text(invite, "id", ""))))));
    }

    private JsonObject teamOptions() {
        return selectedTeam.isEmpty() ? new JsonObject() : with("teamId", selectedTeam);
    }

    private void rankingLayout() {
        int half = (inner - 8) / 2;
        caption(tr("challenge_id"), leftContent(), contentTop, half, MUTED);
        caption(tr("ranking_period"), leftContent() + half + 8, contentTop, half, MUTED);
        primary = input(rankingId, leftContent(), contentTop + fieldOffset(), half, 48);
        secondary = input(rankingPeriod, leftContent() + half + 8, contentTop + fieldOffset(), half, 80);
        int cell = (inner - 9) / 4;
        button(name(rankingScope), leftContent(), filterY(), cell, () -> {
            rankingScope = "PLAYER".equals(rankingScope) ? "TEAM" : "PLAYER";
            applyFields();
        });
        button(name(rankingMetric), leftContent() + cell + 3, filterY(), cell, () -> {
            rankingMetric = "COUNT".equals(rankingMetric) ? "POINTS" : "COUNT";
            applyFields();
        });
        button(tr("select_period"), leftContent() + (cell + 3) * 2, filterY(), cell,
                array(data, "periods").size() > 0 ? this::choosePeriod : null);
        button(tr("apply"), leftContent() + (cell + 3) * 3, filterY(), cell, this::applyFields);
        resultRows(rowStart());
        pagination();
    }

    private void choosePeriod() {
        open(new ChoiceScreen(network, this, tr("select_period"), array(data, "periods"), choice -> {
            rankingPeriod = text(choice, "id", "");
            page = 0;
            rebuild();
            refreshPending = true;
        }));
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
            String title = tr("ranking_row", number(row, "place", 0), text(row, "title", text(row, "name", text(row, "id", ""))));
            String subtitle = join(text(row, "submitter", ""), text(team, "name", ""), date(number(row, "at", 0)),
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
        if (team.has("name")) lines.add(tr("team_name", text(team, "name", "")));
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
            row(text(row, "title", id), join(id, name(text(row, "status", "")), name(text(row, "type", ""))),
                    text(row, "icon", ""), y, () -> open(new ChallengeEditor(network, this, id, false)));
            y += rowStep();
        }
        emptyIfNeeded(y);
        pagination();
    }

    private void showAdmin(Route route, String focus) {
        prepareAdmin(route, focus);
        rebuild();
    }

    void prepareAdmin(Route route, String focus) {
        tab = Tab.ADMIN;
        form = null;
        selectedResult = null;
        adminFocus = focus;
        adminView = route;
        page = 0;
        offset = 0;
        data = new JsonObject();
        refreshPending = true;
    }
    private void adminViewLayout() {
        int y = rowStart();
        button(tr("back"), leftContent(), contentTop, Math.min(110, inner / 2), () -> selectTab(Tab.ADMIN));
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
                String subtitle = join(name(text(reward, "status", "")), text(reward, "eventId", ""),
                        text(reward, "playerName", ""));
                row("#" + id + "  " + rewardLabel(reward), subtitle, text(reward, "item", ""), y,
                        () -> open(new AdminTools(network, this, id)));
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
        beginForm(tr(title), new String[]{label}, values -> {
            JsonObject options = route == Route.RENAME ? teamOptions() : new JsonObject();
            options.addProperty(key, values[0]);
            mutate(route, options);
        });
    }

    private void pairFields(Route route, String title, String first, String key1, String second, String key2) {
        beginForm(tr(title), new String[]{first, second}, values -> {
            JsonObject options = teamOptions();
            options.addProperty(key1, values[0]);
            options.addProperty(key2, values[1]);
            mutate(route, options);
        });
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
        result(text(response, "code", "ok"), true);
        refreshPending = true;
        rebuild();
    }

    private void row(String title, String subtitle, String item, int y, Runnable operation) {
        int itemSpace = item.isEmpty() ? 0 : iconSize() + gap() + 6;
        rowButton(title, subtitle, leftContent() + itemSpace, y, inner - itemSpace, operation);
        if (!item.isEmpty()) icon(item, 0, leftContent() + 3, y + (rowHeight() - iconSize()) / 2);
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
    protected void scroll(int lines) {
        if (detail != null || selectedResult != null || tab == Tab.TEAM && form == null) {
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

    private void paragraph(List<String> lines, String label, String paragraph) {
        if (paragraph.isEmpty()) return;
        if (!label.isEmpty()) lines.add(label);
        lines.addAll(wrap(paragraph, inner - 6));
    }

    private static void conditions(Iterable<JsonElement> items, List<JsonObject> result) {
        for (JsonElement entry : items) {
            JsonObject condition = object(entry);
            if ("MULTIPLE_ITEMS".equals(text(condition, "type", ""))) conditions(array(condition, "items"), result);
            else result.add(condition);
        }
    }

    private static String preview(JsonObject data) {
        List<String> prizes = new ArrayList<>();
        for (JsonElement entry : array(data, "rewards")) {
            if (prizes.size() >= 3) break;
            prizes.add(rewardLabel(object(entry)));
        }
        return String.join(", ", prizes);
    }

    private static String rewardLabel(JsonObject reward) {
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
