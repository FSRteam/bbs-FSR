package mchorse.bbs_mod.ui.dashboard.plugins;

import mchorse.bbs_mod.BBSMod;
import mchorse.bbs_mod.BBSSettings;
import mchorse.bbs_mod.api.plugin.BBSPluginState;
import mchorse.bbs_mod.graphics.texture.Texture;
import mchorse.bbs_mod.l10n.keys.IKey;
import mchorse.bbs_mod.plugin.manager.BBSPluginManager.PluginOperationResult;
import mchorse.bbs_mod.plugin.manager.BBSPluginManager.PluginStatus;
import mchorse.bbs_mod.ui.UIKeys;
import mchorse.bbs_mod.ui.framework.UIContext;
import mchorse.bbs_mod.ui.framework.elements.UIElement;
import mchorse.bbs_mod.ui.framework.elements.UIScrollView;
import mchorse.bbs_mod.ui.framework.elements.buttons.UIButton;
import mchorse.bbs_mod.ui.framework.elements.buttons.UIToggle;
import mchorse.bbs_mod.ui.framework.elements.overlay.UIMessageOverlayPanel;
import mchorse.bbs_mod.ui.framework.elements.overlay.UIOverlay;
import mchorse.bbs_mod.ui.framework.elements.overlay.UIOverlayPanel;
import mchorse.bbs_mod.ui.framework.elements.utils.UIText;
import mchorse.bbs_mod.ui.utils.ScrollDirection;
import mchorse.bbs_mod.utils.colors.Colors;
import mchorse.bbs_mod.utils.resources.Pixels;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.lwjgl.opengl.GL11;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Detail view for a single hot plugin. Works in two modes: inspecting an
 * installed plugin (with lifecycle actions) and previewing a candidate JAR
 * before installing/updating it.
 */
public class UIPluginDetailOverlayPanel extends UIOverlayPanel
{
    private final Runnable refreshCallback;
    private PluginStatus status;
    private PluginJarInfo jarInfo;
    private final boolean installMode;

    private final UIElement actions = new UIElement();
    private final UIScrollView view;
    private Texture iconTexture;
    private long metadataRequest;

    /** Detail view of an installed plugin. */
    public static UIPluginDetailOverlayPanel installed(Runnable refresh, PluginStatus status)
    {
        return new UIPluginDetailOverlayPanel(refresh, status, null, false);
    }

    /** Preview of a candidate JAR that can be installed or updated. */
    public static UIPluginDetailOverlayPanel candidate(Runnable refresh, PluginJarInfo candidate, PluginStatus installedStatus)
    {
        return new UIPluginDetailOverlayPanel(refresh, installedStatus, candidate, true);
    }

    private UIPluginDetailOverlayPanel(Runnable refreshCallback, PluginStatus status, PluginJarInfo jarInfo, boolean installMode)
    {
        super(IKey.raw(displayName(status, jarInfo)));

        this.refreshCallback = refreshCallback;
        this.status = status;
        this.jarInfo = jarInfo;
        this.installMode = installMode;

        this.view = new UIScrollView(ScrollDirection.VERTICAL);
        this.view.relative(this.content).w(1F).h(1F, -28);
        this.view.column(4).scroll().vertical().stretch().padding(8);

        this.actions.relative(this.content).x(6).y(1F, -24).w(1F, -12).h(20).row(4).preferred(0);
        this.content.add(this.view, this.actions);
        this.buildDetails();
        this.buildActions();
        this.markContainer();
    }

    void updateStatus(List<PluginStatus> statuses)
    {
        String id = this.installMode ? this.jarInfo.manifest.id() : this.status.pluginId();
        PluginStatus next = statuses.stream().filter(item -> id.equals(item.pluginId())).findFirst().orElse(null);

        if (Objects.equals(next, this.status))
        {
            return;
        }

        if (!this.installMode && next == null)
        {
            this.close();
            return;
        }

        boolean changed = !this.installMode && (!Objects.equals(this.status.displaySource(), next.displaySource())
            || !this.status.sha256().equals(next.sha256()) || (!next.active() && !this.status.candidateSha256().equals(next.candidateSha256())));
        this.status = next;

        if (changed)
        {
            this.clearIcon();
            this.jarInfo = null;
            this.loadMetadata();
        }

        this.rebuild();
    }

    void loadMetadata()
    {
        long request = ++this.metadataRequest;

        if (this.installMode)
        {
            this.loadIcon(this.jarInfo);
            return;
        }

        if (this.status.displaySource() == null)
        {
            return;
        }

        UIContext context = this.getContext();
        Screen screen = Minecraft.getInstance().screen;
        Path source = this.status.displaySource();

        CompletableFuture.supplyAsync(() -> PluginJarInfo.read(source, false)).thenAcceptAsync(info ->
        {
            if (info != null && request == this.metadataRequest && UIPluginsPanel.isCurrent(this, context, screen)
                && info.manifest.id().equals(this.status.pluginId()))
            {
                this.jarInfo = info;
                this.loadIcon(info);
                this.rebuild();
            }
        }, Minecraft.getInstance());
    }

    private void rebuild()
    {
        this.title.label = this.content.isEnabled() ? IKey.raw(displayName(this.status, this.jarInfo)) : UIKeys.PLUGINS_WORKING;
        this.view.removeAll();
        this.actions.removeAll();
        this.buildDetails();
        this.buildActions();
        this.content.resize();
    }

    private static String displayName(PluginStatus status, PluginJarInfo jarInfo)
    {
        if (jarInfo != null)
        {
            return jarInfo.manifest.displayName();
        }

        if (status != null && status.descriptor() != null)
        {
            return status.descriptor().displayName();
        }

        return status == null ? "" : status.pluginId();
    }

    private void buildDetails()
    {
        var descriptor = this.installMode && this.jarInfo != null
            ? this.jarInfo.manifest.descriptor()
            : (this.status == null ? null : this.status.descriptor());

        this.view.add(new UIIconHeader(this));

        if (this.installMode)
        {
            this.addRow(UIKeys.PLUGINS_DETAIL_INSTALLED_VERSION, this.status == null || this.status.version().isEmpty()
                ? UIKeys.PLUGINS_DETAIL_NOT_INSTALLED.get() : this.status.version());
            this.addRow(UIKeys.PLUGINS_DETAIL_CANDIDATE, this.jarInfo.manifest.version());
            this.addRow(UIKeys.PLUGINS_DETAIL_SHA256, shorten(this.jarInfo.fingerprint.sha256()));
        }
        else
        {
            this.addRow(UIKeys.PLUGINS_DETAIL_RUNNING, this.status.active() ? this.status.version() : UIKeys.PLUGINS_DETAIL_INACTIVE.get());
            if (this.status.active())
            {
                this.addRow(UIKeys.PLUGINS_DETAIL_GENERATION, String.valueOf(this.status.generation()));
                this.addRow(UIKeys.PLUGINS_DETAIL_SHA256, shorten(this.status.sha256()));
            }
            else if (!this.status.version().isEmpty() && (this.status.candidateVersion().isEmpty() || !this.status.enabled()))
            {
                this.addRow(UIKeys.PLUGINS_DETAIL_VERSION, this.status.version());
            }

            if (this.status.enabled() && !this.status.candidateVersion().isEmpty())
            {
                this.addRow(UIKeys.PLUGINS_DETAIL_CANDIDATE, this.status.candidateVersion());
            }

            if (!this.status.candidateSha256().isEmpty())
            {
                this.addRow(this.status.enabled() ? UIKeys.PLUGINS_DETAIL_CANDIDATE_HASH : UIKeys.PLUGINS_DETAIL_SHA256,
                    shorten(this.status.candidateSha256()));
            }

            this.addRow(UIKeys.PLUGINS_DETAIL_STATE, UIKeys.C_PLUGIN_STATE.get(this.status.state()).get());
            this.addRow(UIKeys.PLUGINS_DETAIL_LAST_CHANGE, new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(this.status.lastTransitionMillis())));

            if (isErrorState(this.status.state()) && !this.status.lastMessage().isEmpty())
            {
                this.view.add(label(UIKeys.PLUGINS_DETAIL_LAST_ERROR));
                this.view.add(new UIText(this.status.lastCode() + " · " + this.status.lastMessage()).color(Colors.RED, true));
            }
            else if (this.status.pending() && !this.deferred() && this.status.active() && this.status.candidateSha256().isEmpty())
            {
                this.view.add(new UIText(UIKeys.PLUGINS_PENDING_REMOVAL));
            }
            else if (this.status.pending() && !this.deferred() && !this.status.lastMessage().equals(this.status.lastCode()))
            {
                this.view.add(new UIText(this.status.lastMessage()));
            }

            this.buildPreferences();
        }

        if (descriptor != null)
        {
            this.addRow(UIKeys.PLUGINS_DETAIL_KIND, descriptor.kind().name());
            this.addRow(UIKeys.PLUGINS_DETAIL_SIDE, descriptor.side().name());
            this.addRow(UIKeys.PLUGINS_DETAIL_API, descriptor.api());

            if (!descriptor.capabilities().isEmpty())
            {
                this.addRow(UIKeys.PLUGINS_DETAIL_CAPABILITIES, descriptor.capabilities().stream()
                    .map(Enum::name).collect(Collectors.joining(", ")));
            }

            if (!descriptor.dependencies().isEmpty())
            {
                this.addRow(UIKeys.PLUGINS_DETAIL_DEPENDENCIES, String.join(", ", descriptor.dependencies()));
            }
        }

        if (this.jarInfo != null && this.jarInfo.changelog != null && !this.jarInfo.changelog.isBlank())
        {
            this.view.add(label(UIKeys.PLUGINS_DETAIL_CHANGELOG));

            UIText changelog = new UIText(this.jarInfo.changelog.strip());

            changelog.color(Colors.LIGHTEST_GRAY, false);
            this.view.add(changelog);
        }
    }

    private boolean deferred()
    {
        return this.status != null && this.status.pending() && this.status.state() == BBSPluginState.RELOAD_REJECTED_BUSY;
    }

    private void buildPreferences()
    {
        if (this.deferred())
        {
            return;
        }

        String id = this.status.pluginId();
        if (this.status.descriptor() != null)
        {
            UIToggle watch = new UIToggle(UIKeys.PLUGINS_LOCAL_WATCH, this.status.localWatch(),
                toggle -> this.submit(BBSMod.setPluginLocalWatch(id, toggle.getValue())));

            watch.tooltip(UIKeys.PLUGINS_LOCAL_WATCH_TOOLTIP);
            this.view.add(watch);
        }

        if (this.status.canRestore())
        {
            this.view.add(new UIButton(UIKeys.PLUGINS_ACTION_RESTORE, button -> this.submit(BBSMod.restorePlugin(id))));
        }
    }

    private void buildActions()
    {
        if (this.installMode && !this.deferred())
        {
            PluginJarInfo info = this.jarInfo;
            IKey label = UIKeys.PLUGINS_ACTION_INSTALL;

            if (this.status != null && !this.status.version().isEmpty())
            {
                label = compareVersions(info.manifest.version(), this.status.version()) > 0
                    ? UIKeys.PLUGINS_ACTION_UPDATE.format(info.manifest.version())
                    : UIKeys.PLUGINS_ACTION_REINSTALL;
            }

            this.actions.add(new UIButton(label, button -> this.submit(BBSMod.installPlugin(info.source,
                info.manifest.id(), info.manifest.version(), info.fingerprint.sha256(), info.fingerprint.size()))));
            return;
        }

        PluginStatus item = this.status;
        String id = item.pluginId();

        if (item.pending())
        {
            this.actions.add(new UIButton(UIKeys.PLUGINS_ACTION_CANCEL, button -> this.submit(BBSMod.cancelPendingPlugin(id))));
        }

        if (item.descriptor() == null || this.deferred())
        {
            return;
        }

        if (item.enabled() && (item.active() || !item.candidateSha256().isEmpty()) && item.state() != BBSPluginState.RESTART_REQUIRED)
        {
            String hash = item.candidateSha256().isEmpty() ? item.sha256() : item.candidateSha256();
            IKey label = item.pending() || !item.active() ? UIKeys.PLUGINS_ACTION_APPLY : UIKeys.PLUGINS_ACTION_RELOAD;
            this.actions.add(new UIButton(label, button -> this.submit(BBSMod.applyPlugin(id, hash))));
        }

        if (!item.pending() && item.state() != BBSPluginState.LOGICALLY_UNLOADED)
        {
            IKey label = item.enabled() ? UIKeys.PLUGINS_ACTION_DISABLE : UIKeys.PLUGINS_ACTION_ENABLE;
            this.actions.add(new UIButton(label, button -> this.submit(BBSMod.setPluginEnabled(id, !item.enabled()))));
            this.actions.add(new UIButton(UIKeys.PLUGINS_ACTION_UNINSTALL, button -> this.submit(BBSMod.removePlugin(id))).color(Colors.RED));
        }
    }

    private void submit(CompletableFuture<PluginOperationResult> operation)
    {
        UIContext context = this.getContext();
        Screen screen = Minecraft.getInstance().screen;

        this.content.setEnabled(false);
        this.title.label = UIKeys.PLUGINS_WORKING;
        operation.whenCompleteAsync((result, error) ->
        {
            if (!UIPluginsPanel.isCurrent(this, context, screen))
            {
                return;
            }

            this.content.setEnabled(true);
            this.refreshCallback.run();

            if (error == null && result.success())
            {
                this.close();
                return;
            }

            this.rebuild();
            String message = error != null ? Objects.toString(error.getMessage(), error.toString()) : result.message();
            UIOverlay.addOverlay(context, new UIMessageOverlayPanel(
                this.installMode ? UIKeys.PLUGINS_INSTALL_FAILED : UIKeys.GENERAL_ERROR, IKey.raw(message)));
        }, Minecraft.getInstance());
    }

    private void addRow(IKey label, String value)
    {
        this.view.add(new UIDetailRow(label, value == null ? "" : value));
    }

    private static UIText label(IKey key)
    {
        UIText text = new UIText(key);

        text.color(Colors.A50 | 0xffffff, false);

        return text;
    }

    private static boolean isErrorState(BBSPluginState state)
    {
        return state == BBSPluginState.FAILED || state == BBSPluginState.INCOMPATIBLE || state == BBSPluginState.RESTART_REQUIRED;
    }

    private static String shorten(String sha256)
    {
        return sha256.length() > 16 ? sha256.substring(0, 16) + "…" : sha256;
    }

    /** Lenient dotted-numeric comparison; falls back to string comparison per segment. */
    public static int compareVersions(String a, String b)
    {
        String[] left = a.split("[.\\-+]");
        String[] right = b.split("[.\\-+]");
        int length = Math.max(left.length, right.length);

        for (int i = 0; i < length; i++)
        {
            String l = i < left.length ? left[i] : "0";
            String r = i < right.length ? right[i] : "0";
            int comparison;

            try
            {
                comparison = Integer.compare(Integer.parseInt(l), Integer.parseInt(r));
            }
            catch (NumberFormatException e)
            {
                comparison = l.compareTo(r);
            }

            if (comparison != 0)
            {
                return comparison;
            }
        }

        return 0;
    }

    private void loadIcon(PluginJarInfo info)
    {
        if (info.iconBytes == null)
        {
            return;
        }

        UIContext context = this.getContext();
        Screen screen = Minecraft.getInstance().screen;

        CompletableFuture.supplyAsync(() ->
        {
            try
            {
                return Pixels.fromPNGStream(new ByteArrayInputStream(info.iconBytes));
            }
            catch (Exception ignored)
            {
                return null;
            }
        }).thenAcceptAsync(pixels ->
        {
            if (pixels == null)
            {
                return;
            }

            if (this.jarInfo == info && UIPluginsPanel.isCurrent(this, context, screen))
            {
                this.iconTexture = Texture.textureFromPixels(pixels, GL11.GL_LINEAR);
            }
            else
            {
                pixels.delete();
            }
        }, Minecraft.getInstance());
    }

    @Override
    public void onClose()
    {
        super.onClose();
        this.clearIcon();
    }

    private void clearIcon()
    {
        if (this.iconTexture != null)
        {
            this.iconTexture.delete();
            this.iconTexture = null;
        }
    }

    /** Icon + identity header row. */
    private static class UIIconHeader extends UIElement
    {
        private final UIPluginDetailOverlayPanel panel;

        public UIIconHeader(UIPluginDetailOverlayPanel panel)
        {
            this.panel = panel;
            this.h(40);
        }

        @Override
        public void render(UIContext context)
        {
            int x = this.area.x;
            Texture icon = this.panel.iconTexture;

            if (icon != null)
            {
                context.batcher.fullTexturedBox(icon, x, this.area.y, 36, 36);
                x += 42;
            }

            String name = displayName(this.panel.status, this.panel.jarInfo);
            String id = this.panel.jarInfo != null
                ? this.panel.jarInfo.manifest.id()
                : (this.panel.status == null ? "" : this.panel.status.pluginId());

            var font = context.batcher.getFont();
            context.batcher.textShadow(font.limitToWidth(name, this.area.ex() - x), x, this.area.y + 8, BBSSettings.textColor());
            context.batcher.textShadow(font.limitToWidth(id, this.area.ex() - x), x, this.area.y + 22, Colors.GRAY);

            super.render(context);
        }
    }

    /** Simple "label: value" row rendered on one line. */
    private static class UIDetailRow extends UIElement
    {
        private final IKey label;
        private final String value;

        public UIDetailRow(IKey label, String value)
        {
            this.label = label;
            this.value = value;
            this.h(12);
        }

        @Override
        public void render(UIContext context)
        {
            String prefix = this.label.get();

            context.batcher.textShadow(prefix, this.area.x, this.area.y + 2, Colors.GRAY);
            context.batcher.textShadow(this.value, this.area.x + context.batcher.getFont().getWidth(prefix + " ") + 4, this.area.y + 2, BBSSettings.textColor());

            super.render(context);
        }
    }
}
