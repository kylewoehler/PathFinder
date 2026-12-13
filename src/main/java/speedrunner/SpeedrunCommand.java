package speedrunner;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.server.command.CommandSource;
import net.minecraft.text.LiteralText;
import net.minecraft.util.math.BlockPos;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;

public final class SpeedrunCommand {
    public interface Owner {
        Runner speedrunner$getRunner();
    }

    private static final String USAGE = "/speedrun goto <x> <y> <z> | stop | status";
    private static final CommandDispatcher<CommandSource> COMMANDS = new CommandDispatcher<>();
    public static final LiteralCommandNode<CommandSource> ROOT = COMMANDS.register(
            literal("speedrun").executes(c -> reply(USAGE))
                    .then(literal("goto").then(coordinate("x").then(coordinate("y")
                            .then(coordinate("z").executes(SpeedrunCommand::go)))))
                    .then(literal("stop").executes(c -> runner().stop("Stopped.")))
                    .then(literal("status").executes(c -> reply(runner().status()))));

    private static int go(CommandContext<CommandSource> context) {
        return runner().start(new BlockPos(getInteger(context, "x"),
                getInteger(context, "y"), getInteger(context, "z")));
    }

    private static LiteralArgumentBuilder<CommandSource> literal(String name) {
        return LiteralArgumentBuilder.literal(name);
    }

    private static RequiredArgumentBuilder<CommandSource, Integer> coordinate(String name) {
        return RequiredArgumentBuilder.argument(name, IntegerArgumentType.integer());
    }

    private static ClientPlayerEntity player() {
        return MinecraftClient.getInstance().player;
    }

    private static Runner runner() {
        return ((Owner) player()).speedrunner$getRunner();
    }

    static int reply(String message) {
        player().sendMessage(new LiteralText("[SpeedRunner] " + message), false);
        return 1;
    }

    public static boolean handle(String message, ClientPlayerEntity player) {
        if (!message.equals("/speedrun") && !message.startsWith("/speedrun ")) return false;
        try {
            COMMANDS.execute(message.substring(1).trim(), player.networkHandler.getCommandSource());
        } catch (CommandSyntaxException e) {
            reply(USAGE);
        }
        return true;
    }
}
