package pl.ziomek.fireballplugin;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public class Main extends JavaPlugin {
    private DragonSwordManager manager;

    @Override
    public void onEnable() {
        try {
            manager = new DragonSwordManager(this);
            getServer().getPluginManager().registerEvents(manager, this);

            PluginCommand command = getCommand("give_smoczymiecz");
            if (command == null) {
                getLogger().severe("Nie znaleziono komendy /give_smoczymiecz w plugin.yml.");
                getServer().getPluginManager().disablePlugin(this);
                return;
            }

            command.setExecutor(manager);
            getLogger().info("Plugin Smoczy Miecz zostal zaladowany.");
        } catch (RuntimeException exception) {
            getLogger().severe("Nie udalo sie uruchomic pluginu Smoczy Miecz: " + exception.getMessage());
            exception.printStackTrace();
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        if (manager != null) {
            try {
                manager.cleanup();
            } catch (RuntimeException exception) {
                getLogger().warning("Blad podczas sprzatania Smoczego Miecza: " + exception.getMessage());
            }
        }
    }
}
