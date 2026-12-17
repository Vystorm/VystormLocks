package at.esoren.vystormlocks.locks.menu;

import at.esoren.vystormlocks.LocksPlugin;

import Vystorm.vystorm_core.panel.PanelAction;
import Vystorm.vystorm_core.panel.PanelSpec;
import Vystorm.vystorm_core.panel.Result;
import Vystorm.vystorm_core.picker.PickReturn;
import Vystorm.vystorm_core.picker.PickedPlayer;
import Vystorm.vystorm_core.picker.PlayerPick;
import org.bukkit.entity.Player;

/**
 * Everything that names a type of Vystorm Core 0.71.0 (player picker, pick return, chest fallback with context).
 * Only reached after {@code CoreApi.has("player-picker")} or {@code CoreApi.has("panel-fallback-context")}, so the
 * plugin still loads on Core 0.65.0 to 0.70.x. Server thread only.
 */
final class LocksPicks {
    private LocksPicks() {}

    static void contextFallback(PanelSpec.Builder spec, java.util.function.BiConsumer<Player, String> chest) {
        spec.contextFallback((player, ctx) -> chest.accept(player, ctx.arg()));
    }

    /** "Add buddy" on the screen: the picker comes back to this panel with its argument. */
    static Result pickBuddy(LocksMenu menu, PanelAction a, String arg) {
        a.closeAndThen(player -> pickBuddy(menu, player, arg));
        return Result.ok();
    }

    /** Return to the captured container, including when Core opened the original panel without an argument. */
    static void pickBuddy(LocksMenu menu, Player player, String arg) {
        PickReturn back = PickReturn.panel(menu.plugin().host(), LocksMenu.PANEL, arg);
        menu.core().gui().pickers().players(menu.plugin().host(), player, pick(menu), back);
    }

    static PlayerPick pick(LocksMenu menu) {
        var lang = menu.lang();
        return PlayerPick.builder(lang.ref("menu.pick-title"))
                .subtitle(lang.ref("menu.pick-subtitle"))
                .includeSelf(false)
                .filter((viewer, candidate) -> menu.plugin().sharing().pickable(viewer, candidate.id()))
                .single()
                .onPick((viewer, picks) -> {
                    if (picks.chosen().isEmpty()) return Result.ok();
                    PickedPlayer chosen = picks.chosen().getFirst();
                    LocksPlugin.Msg msg = menu.plugin().sharing().addBuddy(viewer, chosen.id(), chosen.name());
                    String text = lang.plain(viewer, msg.key(), msg.args());
                    return msg.ok() ? Result.ok(text) : Result.error(text);
                })
                .build();
    }
}
