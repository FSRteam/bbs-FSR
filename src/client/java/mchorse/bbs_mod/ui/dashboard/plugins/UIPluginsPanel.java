package mchorse.bbs_mod.ui.dashboard.plugins;

import mchorse.bbs_mod.BBSMod;
import mchorse.bbs_mod.BBSSettings;
import mchorse.bbs_mod.api.plugin.BBSPluginState;
import mchorse.bbs_mod.plugin.manager.BBSPluginManager.PluginStatus;
import mchorse.bbs_mod.ui.UIKeys;
import mchorse.bbs_mod.ui.dashboard.UIDashboard;
import mchorse.bbs_mod.ui.dashboard.panels.UIDashboardPanel;
import mchorse.bbs_mod.ui.framework.UIContext;
import mchorse.bbs_mod.ui.framework.UIScreen;
import mchorse.bbs_mod.ui.framework.elements.UIElement;
import mchorse.bbs_mod.ui.framework.elements.buttons.UIIcon;
import mchorse.bbs_mod.ui.framework.elements.buttons.UIToggle;
import mchorse.bbs_mod.ui.framework.elements.input.list.UIList;
import mchorse.bbs_mod.ui.framework.elements.overlay.UIMessageOverlayPanel;
import mchorse.bbs_mod.ui.framework.elements.overlay.UIOverlay;
import mchorse.bbs_mod.ui.utils.UIFileDialogs;
import mchorse.bbs_mod.ui.utils.UIUtils;
import mchorse.bbs_mod.ui.utils.icons.Icons;
import mchorse.bbs_mod.utils.Direction;
import mchorse.bbs_mod.utils.colors.Colors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Live, read-only view of host plugin diagnostics. All mutations go through the lifecycle queue. */
public class UIPluginsPanel extends UIDashboardPanel
{
    public UIPluginList list;
    public UIIcon rescan;
    public UIIcon openFolder;
    public UIIcon install;
    public UIToggle autoApply;

    private List<PluginStatus> snapshot = List.of();
    private UIPluginDetailOverlayPanel details;
    private long request;

    public UIPluginsPanel(UIDashboard dashboard)
    {
        super(dashboard);

        this.onAppear(this::refresh);
        this.onDisappear(() ->
        {
            this.request++;
            if (this.details != null)
            {
                this.details.close();
            }
        });

        this.rescan = new UIIcon(Icons.REFRESH, (b) -> BBSMod.rescanPlugins());
        this.rescan.tooltip(UIKeys.PLUGINS_RESCAN, Direction.BOTTOM);

        this.openFolder = new UIIcon(Icons.FOLDER, (b) ->
        {
            Path directory = BBSMod.getPluginDirectory();

            if (directory != null)
            {
                CompletableFuture.runAsync(() -> UIUtils.openFolder(directory.toFile()));
            }
        });
        this.openFolder.tooltip(UIKeys.PLUGINS_OPEN_FOLDER, Direction.BOTTOM);

        this.install = new UIIcon(Icons.ADD, (b) -> this.browseForPlugin());
        this.install.tooltip(UIKeys.PLUGINS_INSTALL_BROWSE, Direction.BOTTOM);

        this.autoApply = new UIToggle(UIKeys.PLUGINS_AUTO_APPLY, BBSMod.isPluginAutoApply(), (t) -> BBSMod.setPluginAutoApply(t.getValue()));
        this.autoApply.tooltip(UIKeys.PLUGINS_AUTO_APPLY_TOOLTIP, Direction.BOTTOM);

        this.list = new UIPluginList((selected) ->
        {
            if (!selected.isEmpty())
            {
                this.request++;
                this.openDetail(UIPluginDetailOverlayPanel.installed(this::refresh, selected.get(0)));
            }
        });
        this.list.background();

        this.rescan.relative(this).x(10).y(10).wh(20, 20);
        this.openFolder.relative(this).x(32).y(10).wh(20, 20);
        this.install.relative(this).x(54).y(10).wh(20, 20);
        this.autoApply.relative(this).x(84).y(12).w(120).h(16);
        this.list.relative(this).x(10).y(36).w(1F, -20).h(1F, -46);

        this.add(this.rescan, this.openFolder, this.install, this.autoApply, this.list);
        this.markContainer();
    }

    @Override
    public void update()
    {
        super.update();
        this.refresh();
    }

    public void refresh()
    {
        boolean online = BBSMod.getPluginDirectory() != null;

        this.rescan.setEnabled(online);
        this.openFolder.setEnabled(online);
        this.install.setEnabled(online);
        this.autoApply.setEnabled(online);
        this.autoApply.setValue(BBSMod.isPluginAutoApply());
        if (!online && this.details != null)
        {
            this.details.close();
        }

        List<PluginStatus> statuses = BBSMod.getPluginDiagnostics();

        if (this.snapshot.equals(statuses))
        {
            return;
        }

        this.snapshot = statuses;
        /* UIList.setList retains the selection by ID and clamps the existing scroll to the new size. */
        this.list.setList(new ArrayList<>(statuses));

        if (this.details != null)
        {
            this.details.updateStatus(statuses);
        }
    }

    private void openDetail(UIPluginDetailOverlayPanel panel)
    {
        this.details = panel;
        panel.onClose((event) -> this.details = null);
        UIOverlay.addOverlay(this.getContext(), panel, 320, 320);
        panel.loadMetadata();
    }

    private void browseForPlugin()
    {
        long current = ++this.request;
        UIContext context = this.getContext();
        Screen screen = Minecraft.getInstance().screen;

        UIFileDialogs.pickFile(UIKeys.PLUGINS_INSTALL_BROWSE, null, new String[] {"*.jar"}, null, (file) ->
        {
            if (current != this.request || !isCurrent(this.install, context, screen))
            {
                return;
            }

            CompletableFuture.supplyAsync(() -> PluginJarInfo.read(file.toPath(), true)).whenCompleteAsync((candidate, error) ->
            {
                if (current != this.request || !isCurrent(this.install, context, screen))
                {
                    return;
                }

                if (candidate == null)
                {
                    UIOverlay.addOverlay(context, new UIMessageOverlayPanel(UIKeys.PLUGINS_INSTALL_BROWSE, UIKeys.PLUGINS_INSTALL_INVALID));
                    return;
                }

                this.refresh();
                PluginStatus installed = this.snapshot.stream()
                    .filter(status -> status.pluginId().equals(candidate.manifest.id())).findFirst().orElse(null);

                this.openDetail(UIPluginDetailOverlayPanel.candidate(this::refresh, candidate, installed));
            }, Minecraft.getInstance());
        });
    }

    static boolean isCurrent(UIElement owner, UIContext context, Screen screen)
    {
        if (context == null || owner.getContext() != context || Minecraft.getInstance().screen != screen
            || !(screen instanceof UIScreen uiScreen) || uiScreen.getMenu() != context.menu)
        {
            return false;
        }

        for (UIElement element = owner; element != null; element = element.getParent())
        {
            if (!element.isEnabled())
            {
                return false;
            }
        }

        return context.menu.getRoot().isDescendant(owner);
    }

    @Override
    public void render(UIContext context)
    {
        super.render(context);

        if (this.list.getList().isEmpty())
        {
            Path directory = BBSMod.getPluginDirectory();
            String message = directory == null
                ? UIKeys.PLUGINS_RUNTIME_OFFLINE.get()
                : UIKeys.PLUGINS_EMPTY.format(directory.toString()).get();

            context.batcher.textCard(message,
                this.list.area.mx() - context.batcher.getFont().getWidth(message) / 2,
                this.list.area.my(), Colors.WHITE, Colors.A50);
        }
    }

    public static class UIPluginList extends UIList<PluginStatus>
    {
        public UIPluginList(Consumer<List<PluginStatus>> callback)
        {
            super(callback, (left, right) -> left.pluginId().equals(right.pluginId()));
            this.scroll.scrollItemSize = 20;
        }

        @Override
        protected String elementToString(UIContext context, int i, PluginStatus element)
        {
            String name = element.descriptor() != null ? element.descriptor().displayName() : element.pluginId();

            return name + " " + element.version();
        }

        @Override
        protected void renderElementPart(UIContext context, PluginStatus element, int i, int x, int y, boolean hover, boolean selected)
        {
            int color = stateColor(element.state());
            int middle = y + this.scroll.scrollItemSize / 2;

            context.batcher.box(x + 6, middle - 3, x + 12, middle + 3, element.active() ? stateColor(BBSPluginState.ACTIVE) : color);

            String name = this.elementToString(context, i, element);
            String state = UIKeys.C_PLUGIN_STATE.get(element.state()).get();

            if (element.active() && element.state() != BBSPluginState.ACTIVE)
            {
                state = UIKeys.C_PLUGIN_STATE.get(BBSPluginState.ACTIVE).get() + " · " + state;
            }

            var font = context.batcher.getFont();
            int stateX = this.area.ex() - 8 - font.getWidth(state);
            int textY = middle - font.getHeight() / 2;

            context.batcher.textShadow(font.limitToWidth(name, stateX - x - 24), x + 18, textY, hover ? BBSSettings.highlightColor() : BBSSettings.textColor());
            context.batcher.textShadow(state, stateX, textY, color);
        }

        public static int stateColor(BBSPluginState state)
        {
            return switch (state)
            {
                case ACTIVE -> 0xff4caf50;
                case FAILED, INCOMPATIBLE -> 0xffe53935;
                case RESTART_REQUIRED, RELOAD_REJECTED_BUSY -> 0xffff9800;
                case DISABLED, LOGICALLY_UNLOADED -> 0xff9e9e9e;
                case RELOAD_PENDING, STAGED, PREPARING, DISCOVERED, VALIDATED -> 0xffffeb3b;
                case DRAINING, UNLOADING -> 0xff64b5f6;
            };
        }
    }
}
