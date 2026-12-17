package at.esoren.vystormlocks.command;

import at.esoren.vystormlocks.Feature;
import at.esoren.vystormlocks.LocksPlugin;

import Vystorm.vystorm_core.commands.Arg;
import Vystorm.vystorm_core.commands.CommandSpec;
import java.util.List;
import java.util.Locale;

/**
 * Builds the player command trees and their live visibility checks on the server thread only.
 * Internal, not API.
 */
public final class LocksCommands {
    private LocksCommands() {}

    /**
     * Lists a command in help and tab completion only while its switch (and locks.enabled) is on, asked at every
     * completion so a switch applies at once; while off it still answers the off message.
     */
    private static CommandSpec.Builder gate(CommandSpec.Builder node, LocksPlugin p, Feature feature) {
        return p == null ? node : node.visibleWhen(() -> LocksPlugin.enabled(p, feature));
    }

    public static CommandSpec vlock(LocksPlugin p) {
        return gate(CommandSpec.command("vlock"), p, Feature.LOCKS)
                .aliases("lock")
                .playerOnly().permission(LocksPlugin.USE)
                .executes(ctx -> p.openMenu(ctx.player()))
                .sub("remember", s -> gate(s, p, Feature.PASSWORDS).arg(Arg.integer("minutes", 0, 60))
                        .executes(ctx -> p.actions().remember(ctx.player(), ctx.get("minutes"))))
                .sub("select", s -> gate(s, p, Feature.BUDDIES).executes(ctx -> p.sharing().select(ctx.player())))
                .sub("grant", s -> gate(s, p, Feature.BUDDIES).arg(Arg.playerName("player"))
                        .executes(ctx -> p.sharing().share(ctx.player(), ctx.input("player"), true)))
                .sub("revoke", s -> gate(s, p, Feature.BUDDIES).arg(Arg.word("player"))
                        .executes(ctx -> p.sharing().share(ctx.player(), ctx.input("player"), false)))
                .sub("access", s -> gate(s, p, Feature.ACCESS_MODES).playerOnly().arg(Arg.word("mode").suggests(List.of("private", "deposit", "view")))
                        .executes(ctx -> p.actions().access(ctx.player(), ctx.get("mode"))))
                .sub("public", s -> gate(s, p, Feature.AUTO_PROTECT).playerOnly().executes(ctx -> p.sessions().publicPlacement(ctx.player())))
                .sub("info", s -> gate(s, p, Feature.MANUAL).playerOnly().executes(ctx -> p.actions().info(ctx.player())))
                .sub("on", s -> gate(s, p, Feature.MANUAL).playerOnly().executes(ctx -> p.actions().protect(ctx.player())))
                .sub("off", s -> gate(s, p, Feature.MANUAL).playerOnly().executes(ctx -> p.actions().unprotect(ctx.player())))
                .sub("password", s -> gate(s, p, Feature.PASSWORDS).playerOnly().arg(Arg.word("password").optional().suggests(List.of("clear")))
                        .executes(ctx -> p.actions().password(ctx.player(), ctx.input("password"))))
                .sub("unlock", s -> gate(s, p, Feature.PASSWORDS).playerOnly().arg(Arg.word("password"))
                        .executes(ctx -> p.actions().unlock(ctx.player(), ctx.get("password"))))
                .build();
    }

    public static CommandSpec chestbuddy(LocksPlugin p) {
        return gate(CommandSpec.command("chestbuddy"), p, Feature.BUDDIES)
                .playerOnly().permission(LocksPlugin.USE)
                .executes(ctx -> p.openBuddies(ctx.player()))
                .sub("add", s -> s.playerOnly().arg(Arg.playerName("player").suggests((ctx, prefix) -> p.sharing().addSuggestions(ctx.player(), prefix))).executes(ctx -> p.sharing().buddyAdd(ctx.player(), ctx.get("player"))))
                .sub("remove", s -> s.playerOnly().arg(Arg.word("player").suggests((ctx, prefix) -> p.sharing().buddyNames(ctx.player()).stream()
                        .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))).toList()))
                        .executes(ctx -> p.sharing().buddyRemove(ctx.player(), ctx.get("player"))))
                .sub("list", s -> s.playerOnly().executes(ctx -> p.sharing().buddyList(ctx.player())))
                .build();
    }
}
