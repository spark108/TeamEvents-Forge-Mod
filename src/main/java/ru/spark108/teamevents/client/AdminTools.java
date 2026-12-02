package ru.spark108.teamevents.client;

import com.google.gson.JsonObject;
import net.minecraft.client.gui.GuiTextField;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import static ru.spark108.teamevents.network.ViewData.text;

final class AdminTools extends EventScreen {
    private final Dashboard parent;
    private String rewardId = "";
    private GuiTextField input;
    AdminTools(EventNetwork network, Dashboard parent) {
        super(network);
        this.parent = parent;
    }

    @Override protected void start() {}
    @Override protected String heading() { return tr("tools"); }
    @Override protected int navigationRows() { return 0; }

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
        button(tr("wipe"), x, y, third, () -> confirmed(Route.ADMIN_WIPE, new JsonObject(), tr("wipe_confirm"), this::showResult));
        button(tr("pending_rewards"), x + third + 3, y, third, () -> open(parent.rewardQueue(this, false)));
        button(tr("reward_conflicts"), x + (third + 3) * 2, y, third, () -> open(parent.rewardQueue(this, true)));
        y += buttonStep();
        caption(tr("reward_id"), x, y, inner, MUTED);
        input = input(rewardId, x, y + fieldOffset(), inner, 19);
        y += fieldStep();
        button(tr("inspect"), x, y, third, this::inspectReward);
        button(tr("back"), x, footerY(), inner, () -> {
            parent.invalidated();
            open(parent);
        });
    }

    private void run(Route route) {
        remember();
        request(route, new JsonObject(), this::showResult);
    }

    private void inspectReward() {
        remember();
        long id;
        try {
            id = Long.parseLong(rewardId.trim());
            if (id < 1) throw new NumberFormatException();
        } catch (NumberFormatException exception) {
            result("invalid_number", false);
            return;
        }
        open(new RewardReview(network, this, id));
    }

    private void showResult(JsonObject value) {
        if (EventNetwork.success(value)) {
            result(text(value, "code", "ok"), true);
        }
    }
}
