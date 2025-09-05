package com.snow;



import com.snow.command.CommandSnowflake;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;

@Mod(modid = "snowflake", name = "Snowflake Generator", version = "1.0")
public class SnowflakeMod {
    @Mod.EventHandler
    public void serverStart(FMLServerStartingEvent event) {
        event.registerServerCommand(new CommandSnowflake()); // 注册命令
        MinecraftForge.EVENT_BUS.register(new CommandSnowflake.SnowflakeHandler());
    }


}///snowflake ~ ~ ~ minecraft:ice 25 500
///snowflake ~ ~ ~ minecraft:snow 30 300 true true
