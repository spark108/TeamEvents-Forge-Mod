package ru.spark108.teamevents.client;

import com.google.gson.JsonObject;
import net.minecraft.client.gui.GuiTextField;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import static ru.spark108.teamevents.network.ViewData.number;
import static ru.spark108.teamevents.network.ViewData.object;
import static ru.spark108.teamevents.network.ViewData.text;

final class AdminTools extends EventScreen {
    private final Dashboard parent;
    private String rewardId = "";
    private GuiTextField input;
    private JsonObject reward = new JsonObject();

    AdminTools(EventNetwork network, Dashboard parent) {
        this(network, parent, 0);
    }

    AdminTools(EventNetwork network, Dashboard parent, long selected) {
        super(network);
        this.parent = parent;
        if (selected > 0) rewardId = Long.toString(selected);
    }

    @Override protected void start() {
        if (!rewardId.isEmpty()) rewardAction(Route.ADMIN_REWARD_INSPECT);
    }
    @Override protected String heading() { return tr("tools"); }
    @Override protected boolean adminTypeface() { return true; }

    @Override
    protected void remember() {
        if (input != null) rewardId = input.getText();
    }

    @Override
    protected void layout() {
        int x = leftContent();
        int third = (inner - 6) / 3;
        int y = navigationY();
        button(tr("backup"), x, y, third, () -> run(Route.ADMIN_BACKUP));
        button(tr("reload"), x + third + 3, y, third, () -> run(Route.ADMIN_RELOAD));
        button(tr("sync"), x + (third + 3) * 2, y, third, () -> run(Route.ADMIN_SYNC));
        y += buttonStep();
        int half = (inner - 4) / 2;
        button(tr("wipe"), x, y, half, () -> confirmed(Route.ADMIN_WIPE, new JsonObject(), tr("wipe_confirm"), this::showResult));
        button(tr("pending_rewards"), x + half + 4, y, half, () -> {
            parent.prepareAdmin(Route.ADMIN_REWARD_LIST, "");
            open(parent);
        });
        y += buttonStep();
        caption(tr("reward_id"), x, y, inner, MUTED);
        input = input(rewardId, x, y + fieldOffset(), inner, 19);
        y += fieldStep();
        button(tr("inspect"), x, y, third, () -> rewardAction(Route.ADMIN_REWARD_INSPECT));
        button(tr("retry"), x + third + 3, y, third, () -> rewardAction(Route.ADMIN_REWARD_RETRY));
        button(tr("cancel_reward"), x + (third + 3) * 2, y, third, () -> rewardAction(Route.ADMIN_REWARD_CANCEL));
        if (reward.has("id")) {
            caption("#" + number(reward, "id", 0) + "  •  " + name(text(reward, "status", "")) + "  •  "
                    + name(text(reward, "type", "")) + " × " + number(reward, "amount", 0), x, y + buttonStep(), inner, INK);
            String reason = text(reward, "reason", "");
            caption(reason.isEmpty() ? text(reward, "eventId", "") :
                    resultText(reason), x, y + buttonStep() + lineHeight(), inner, MUTED);
        }
        button(tr("back"), x, footerY(), inner, () -> {
            parent.invalidated();
            open(parent);
        });
    }

    private void run(Route route) {
        remember();
        request(route, new JsonObject(), this::showResult);
    }

    private void rewardAction(Route route) {
        remember();
        long id;
        try {
            id = Long.parseLong(rewardId.trim());
            if (id < 1) throw new NumberFormatException();
        } catch (NumberFormatException exception) {
            result("invalid_number", false);
            return;
        }
        JsonObject input = Dashboard.withNumber("id", id);
        if (route == Route.ADMIN_REWARD_INSPECT) {
            request(route, input, value -> {
                if (EventNetwork.success(value)) {
                    reward = object(value, "reward");
                    if (!reward.has("id")) reward = value;
                    rebuild();
                }
            });
        } else {
            confirmed(route, input, tr(route == Route.ADMIN_REWARD_CANCEL ? "cancel_reward_confirm" : "retry_reward_confirm"),
                    this::showResult);
        }
    }

    private void showResult(JsonObject value) {
        if (EventNetwork.success(value)) {
            reward = new JsonObject();
            result(text(value, "code", "ok"), true);
            rebuild();
        }
    }
}
