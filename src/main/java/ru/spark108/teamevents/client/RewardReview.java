package ru.spark108.teamevents.client;

import com.google.gson.JsonObject;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import java.util.ArrayList;
import java.util.List;

import static ru.spark108.teamevents.network.ViewData.number;
import static ru.spark108.teamevents.network.ViewData.object;
import static ru.spark108.teamevents.network.ViewData.text;

final class RewardReview extends EventScreen {
    private final EventScreen parent;
    private final long id;
    private JsonObject reward = new JsonObject();
    private int offset, maximum;

    RewardReview(EventNetwork network, EventScreen parent, long id) {
        super(network);
        this.parent = parent;
        this.id = id;
    }

    @Override protected void start() { load("", false); }
    @Override protected String heading() { return tr("reward_review", id); }
    @Override protected int navigationRows() { return 0; }
    @Override protected void scroll(int lines) { scrollTo(offset + lines * lineHeight()); }

    @Override
    protected void layout() {
        int x = leftContent();
        int third = (inner - 2 * gap()) / 3;
        int middle = x + third + gap();
        int right = middle + third + gap();
        int lastWidth = rightContent() - right;
        String state = text(reward, "status", "");
        boolean conflict = "FAILED".equals(state) || "REVIEW_REQUIRED".equals(state);
        int top = contentTop;
        button(tr("copy_reward_details"), x, top, third, reward.has("id") ? this::copyDetails : null);
        button(tr("retry"), middle, top, third,
                conflict ? () -> change(Route.ADMIN_REWARD_RETRY, "retry_reward_confirm") : null);
        button(tr("cancel_reward"), right, top, lastWidth,
                conflict || "PENDING".equals(state) ? () -> change(Route.ADMIN_REWARD_CANCEL, "cancel_reward_confirm") : null);

        String item = text(reward, "item", "");
        if (!item.isEmpty()) headingIcon(item, (int) number(reward, "metadata", 0));
        detailsLayout(top + buttonStep());

        button(tr("back"), x, footerY(), third, () -> {
            parent.invalidated();
            open(parent);
        });
        button(tr("issue_reward_now"), middle, footerY(), third,
                conflict ? () -> change(Route.ADMIN_REWARD_ISSUE, "issue_reward_confirm") : null);
        filledAccent(button(tr("mark_reward_delivered"), right, footerY(), lastWidth,
                conflict ? () -> change(Route.ADMIN_REWARD_RESOLVE, "mark_reward_delivered_confirm") : null));
    }

    private void detailsLayout(int top) {
        int width = inner - 2 * gap();
        int height = contentEnd - top;
        if (height <= 2 * gap()) return;
        List<String> lines = new ArrayList<>();
        for (String detail : details()) lines.addAll(wrap(detail, width));
        if (lines.isEmpty()) return;
        int textTop = top + gap();
        int shown = Math.max(0, (height - 2 * gap()) / lineHeight());
        maximum = Math.max(0, lines.size() - shown) * lineHeight();
        offset = Math.min(offset, maximum);
        int first = offset / lineHeight();
        surface(leftContent(), top, rightContent(), contentEnd, CARD);
        for (int i = first; i < lines.size() && i < first + shown; i++) {
            caption(lines.get(i), leftContent() + gap(), textTop + (i - first) * lineHeight(), width, i == 0 ? ACCENT : INK);
        }
        scrollIndicator(offset, shown * lineHeight(), lines.size() * lineHeight(), top, contentEnd, this::scrollTo);
    }

    private void scrollTo(int position) {
        int next = Math.max(0, Math.min(maximum, position));
        if (next == offset) return;
        offset = next;
        rebuild();
    }

    private List<String> details() {
        List<String> lines = new ArrayList<>();
        if (!reward.has("id")) return lines;
        lines.add(tr("reward_review_status", name(text(reward, "status", ""))));
        lines.add(tr("reward_review_player", text(reward, "playerName", "—")));
        String playerId = text(reward, "playerId", "");
        if (!playerId.isEmpty()) lines.add(tr("reward_review_player_id", playerId));
        lines.add(tr("reward_review_event", text(reward, "eventTitle", text(reward, "eventId", "—"))));
        lines.add(tr("reward_review_value", Dashboard.rewardLabel(reward)));
        String reason = text(reward, "reason", "");
        if (!reason.isEmpty()) lines.add(tr("reward_review_reason", resultText(reason)));
        if (reward.has("item")) lines.add(tr("reward_review_metadata", number(reward, "metadata", 0)));
        String tag = text(reward, "nbt", "");
        if (!tag.isEmpty()) lines.add(tr("field_nbt") + " · " + tag);
        String command = text(reward, "command", "");
        if (!command.isEmpty()) lines.add(tr("field_command") + " · " + command);
        return lines;
    }

    private void copyDetails() {
        setClipboardString(heading() + "\n" + String.join("\n", details()));
        result("reward_details_copied", true);
    }

    private void load(String message, boolean success) {
        request(Route.ADMIN_REWARD_INSPECT, Dashboard.withNumber("id", id), response -> {
            if (!EventNetwork.success(response)) return;
            reward = object(response, "reward");
            rebuild();
            if (!message.isEmpty()) result(message, success);
        });
    }

    private void change(Route route, String question) {
        confirmed(route, Dashboard.withNumber("id", id), tr(question),
                response -> load(text(response, "code", "server_error"), EventNetwork.success(response)));
    }
}
