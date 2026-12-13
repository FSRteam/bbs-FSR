package mchorse.bbs_mod.cubic.model;

import mchorse.bbs_mod.cubic.data.model.ModelGroup;
import mchorse.bbs_mod.cubic.data.model.ModelCube;
import mchorse.bbs_mod.utils.PNGEncoder;
import mchorse.bbs_mod.utils.resources.Pixels;
import mchorse.bbs_mod.utils.colors.Colors;
import org.joml.Vector2f;
import mchorse.bbs_mod.data.types.BaseType;
import mchorse.bbs_mod.cubic.data.model.Model;
import mchorse.bbs_mod.BBSMod;
import mchorse.bbs_mod.cubic.ModelInstance;
import mchorse.bbs_mod.cubic.MolangHelper;
import mchorse.bbs_mod.cubic.model.config.ModelConfig;
import mchorse.bbs_mod.cubic.ik.ModelIKRuntime;
import mchorse.bbs_mod.cubic.physics.ModelPhysicsRuntime;
import mchorse.bbs_mod.cubic.model.loaders.BOBJModelLoader;
import mchorse.bbs_mod.cubic.model.loaders.CubicModelLoader;
import mchorse.bbs_mod.cubic.model.loaders.GeoCubicModelLoader;
import mchorse.bbs_mod.cubic.model.loaders.IModelLoader;
import mchorse.bbs_mod.cubic.model.loaders.JemModelLoader;
import mchorse.bbs_mod.cubic.model.loaders.VoxModelLoader;
import mchorse.bbs_mod.data.DataToString;
import mchorse.bbs_mod.data.types.MapType;
import mchorse.bbs_mod.math.molang.MolangParser;
import mchorse.bbs_mod.resources.AssetProvider;
import mchorse.bbs_mod.resources.Link;
import mchorse.bbs_mod.utils.IOUtils;
import mchorse.bbs_mod.utils.StringUtils;
import mchorse.bbs_mod.utils.pose.ModelConstraintsManager;
import mchorse.bbs_mod.utils.pose.ModelIKManager;
import mchorse.bbs_mod.utils.pose.ModelPhysicsManager;
import mchorse.bbs_mod.utils.pose.PoseManager;
import mchorse.bbs_mod.utils.pose.ShapeKeysManager;
import mchorse.bbs_mod.utils.watchdog.IWatchDogListener;
import mchorse.bbs_mod.utils.watchdog.WatchDogEvent;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

public class ModelManager implements IWatchDogListener
{
    public static final String MODELS_PREFIX = "models/";
    private static final int NEW_MODEL_TEXTURE = 64;
    private static final int NEW_MODEL_CUBE = 16;

    /**
     * Model loaders an addon added.
     *
     * <p>Each load creates fresh built-in and addon loaders from these suppliers. The public
     * prototype list is rebuilt on reload, while registered factories survive it.</p>
     */
    private static final List<Supplier<IModelLoader>> EXTRA_LOADERS = new CopyOnWriteArrayList<>();

    public final Map<String, ModelInstance> models = new ConcurrentHashMap<>();

    /** Keys ever queued for the background loader — a failed load is never retried until forgotten. */
    private final Map<String, Request> requested = new ConcurrentHashMap<>();

    /** Identity guards publication if a plugin asset changes while the worker is reading it. */
    static final class Request
    {
        final String id;
        volatile Set<Link> externalAnimations = Set.of();

        Request(String id)
        {
            this.id = id;
        }
    }

    public final List<IModelLoader> loaders = new ArrayList<>();
    public final AssetProvider provider;
    public final MolangParser parser;

    private ModelLoader loader = new ModelLoader(this);

    public ModelManager(AssetProvider provider)
    {
        this.provider = provider;
        this.parser = new MolangParser();

        MolangHelper.registerVars(this.parser);

        this.setupLoaders();
    }

    /** Teaches BBS to read a model format of an addon's. */
    public static void registerLoader(Supplier<IModelLoader> loader)
    {
        if (loader != null)
        {
            EXTRA_LOADERS.add(loader);
        }
    }

    /** Removes a previously added loader supplier; returns whether it was there. */
    public static boolean unregisterLoader(Supplier<IModelLoader> loader)
    {
        return loader != null && EXTRA_LOADERS.remove(loader);
    }

    /** The loader suppliers added so far, in registration order. */
    public static List<Supplier<IModelLoader>> getRegisteredLoaders()
    {
        return java.util.Collections.unmodifiableList(EXTRA_LOADERS);
    }

    private void setupLoaders()
    {
        this.loaders.clear();
        this.loaders.addAll(createLoaders());
    }

    /** Isolate stateful built-ins and addon supplier instances between model loads. */
    private static List<IModelLoader> createLoaders()
    {
        List<IModelLoader> loaders = new ArrayList<>();

        loaders.add(new BOBJModelLoader());
        loaders.add(new CubicModelLoader());
        loaders.add(new GeoCubicModelLoader());
        loaders.add(new JemModelLoader());
        loaders.add(new VoxModelLoader());

        for (Supplier<IModelLoader> extra : EXTRA_LOADERS)
        {
            IModelLoader loader = extra.get();

            if (loader != null)
            {
                loaders.add(loader);
            }
        }

        return loaders;
    }

    /**
     * Get all models that can be loaded by
     */
    public List<String> getAvailableKeys()
    {
        List<Link> models = new ArrayList<>(BBSMod.getProvider().getLinksFromPath(Link.assets("models"), true));
        Set<String> keys = new HashSet<>();

        models.sort((a, b) -> a.toString().compareToIgnoreCase(b.toString()));

        for (Link link : models)
        {
            if (this.isRelodable(link))
            {
                String path = link.path;

                int slash = path.indexOf('/');
                int lastSlash = path.lastIndexOf('/');

                if (slash != lastSlash)
                {
                    path = path.substring(slash + 1, lastSlash);

                    keys.add(path);
                }
            }
        }

        return new ArrayList<>(keys);
    }

    public ModelInstance getModel(String id)
    {
        ModelInstance model = this.models.get(id);

        if (model != null)
        {
            return model;
        }

        /* Queued exactly once; a failed load stays in requested and is never retried, which
         * is what the old null-in-the-map marker meant. */
        if (!this.requested.containsKey(id))
        {
            Request request = new Request(id);

            if (this.requested.putIfAbsent(id, request) == null)
            {
                this.loader.add(request);
            }
        }

        return null;
    }

    Request request(String id)
    {
        return this.requested.computeIfAbsent(id, Request::new);
    }

    public ModelInstance loadModel(String id)
    {
        return this.loadModel(this.request(id));
    }

    ModelInstance loadModel(Request request)
    {
        String id = request.id;

        if (this.requested.get(id) != request)
        {
            return null;
        }

        ModelInstance model = null;
        Link modelLink = Link.assets(MODELS_PREFIX + id);
        Collection<Link> links = this.provider.getLinksFromPath(modelLink, true);
        MapType config = this.loadConfig(modelLink);

        if (config != null && config.has("animations"))
        {
            Set<Link> animations = new HashSet<>();

            for (BaseType animation : config.getList("animations"))
            {
                if (animation.isString())
                {
                    animations.add(Link.create(animation.asString()));
                }
            }

            request.externalAnimations = Set.copyOf(animations);
        }

        for (IModelLoader loader : createLoaders())
        {
            model = loader.load(id, this, modelLink, links, config);

            if (model != null)
            {
                break;
            }
        }

        if (model == null)
        {
            System.err.println("Model \"" + id + "\" wasn't loaded properly, or was loaded with no top level groups!");
        }
        else
        {
            System.out.println("Model \"" + id + "\" was loaded!");

            synchronized (this.requested)
            {
                if (this.requested.get(id) != request)
                {
                    return null;
                }

                model.setup();
                this.models.put(id, model);
            }
        }

        return model;
    }

    private MapType loadConfig(Link modelLink)
    {
        try (InputStream asset = this.provider.getAsset(modelLink.combine("config.json")))
        {
            String string = IOUtils.readText(asset);

            return (MapType) DataToString.fromString(string);
        }
        catch (Exception e)
        {}

        return null;
    }

    /**
     * Write a model's {@link ModelConfig} back to its {@code config.json}, in the user assets folder
     * ({@code config/bbs/assets/models/<id>/}). For a built-in model served from the jar this forks a
     * user copy that overrides it on the next load. Returns whether the file was written.
     */
    public boolean saveConfig(String id, ModelConfig config)
    {
        return this.saveConfig(id, config.toData().asMap());
    }

    public boolean saveConfig(String id, MapType data)
    {
        File file = this.provider.getFile(Link.assets(MODELS_PREFIX + id).combine("config.json"));

        if (file == null)
        {
            return false;
        }

        file.getParentFile().mkdirs();

        return DataToString.writeSilently(file, data, true);
    }

    public void reload()
    {
        synchronized (this.requested)
        {
            this.requested.clear();
        }

        for (ModelInstance model : this.models.values())
        {
            if (model != null)
            {
                model.delete();
            }
        }

        this.models.clear();
        ModelIKRuntime.clearCache();
        ModelPhysicsRuntime.clearCache();
        PoseManager.INSTANCE.clear();
        ShapeKeysManager.INSTANCE.clear();
        ModelIKManager.INSTANCE.clear();
        ModelPhysicsManager.INSTANCE.clear();
        ModelConstraintsManager.INSTANCE.clear();
        this.setupLoaders();
    }

    /** Recursive loaders may use a nested file as well as the immediate parent model. */
    public void invalidateAssets(Set<Link> changes)
    {
        Set<String> affected = new HashSet<>();

        for (Link link : changes)
        {
            String path = link.path.substring(MODELS_PREFIX.length());
            String group = StringUtils.parentPath(path);

            switch (StringUtils.fileName(path))
            {
                case "poses.json" -> PoseManager.INSTANCE.invalidate(group);
                case "shape_keys.json" -> ShapeKeysManager.INSTANCE.invalidate(group);
                case "ik_presets.json" -> ModelIKManager.INSTANCE.invalidate(group);
                case "physics_presets.json" -> ModelPhysicsManager.INSTANCE.invalidate(group);
                case "constraints_presets.json" -> ModelConstraintsManager.INSTANCE.invalidate(group);
                default ->
                {
                    while (!group.isEmpty())
                    {
                        if (this.requested.containsKey(group) || this.models.containsKey(group))
                        {
                            affected.add(group);
                        }

                        group = StringUtils.parentPath(group);
                    }
                }
            }
        }

        for (Request request : this.requested.values())
        {
            if (request.externalAnimations.stream().anyMatch(changes::contains))
            {
                affected.add(request.id);
            }
        }

        affected.forEach(this::forget);
    }

    public boolean isRelodable(Link link)
    {
        if (!link.path.startsWith(MODELS_PREFIX))
        {
            return false;
        }

        if (link.path.contains("/animations/") || link.path.contains("/shapes/"))
        {
            return false;
        }

        return link.path.endsWith(".bbs.json")
            || link.path.endsWith(".geo.json")
            || link.path.endsWith(".bobj")
            || link.path.endsWith(".obj")
            || link.path.endsWith(".animation.json")
            || link.path.endsWith(".jem")
            || link.path.endsWith(".jpm")
            || link.path.endsWith(".vox")
            || link.path.endsWith("/config.json");
    }

    /**
     * Watch dog listener implementation. This is a pretty bad hardcoded
     * solution that would only work for the cubic model loader.
     */
    @Override
    public void accept(Path path, WatchDogEvent event)
    {
        Link link = BBSMod.getProvider().getLink(path.toFile());

        if (link == null)
        {
            return;
        }

        if (!link.path.startsWith(MODELS_PREFIX))
        {
            return;
        }

        String modelPath = link.path.substring(MODELS_PREFIX.length());

        if (this.isRelodable(link))
        {
            /* A model is the folder the file sits in. */
            this.forget(StringUtils.parentPath(modelPath));

            return;
        }

        /* Not a file a loader reads. A deleted model folder arrives exactly this way - by the time the
         * event is handled the path is no longer a directory, so it names the model itself - and without
         * this a model deleted and put back under the same name came back as the copy still in memory,
         * which is what made a rejoin the only way to see it change. */
        this.forget(modelPath);

        for (String key : new ArrayList<>(this.models.keySet()))
        {
            if (key.startsWith(modelPath + "/"))
            {
                this.forget(key);
            }
        }
    }

    /**
     * Drop every model of a folder, so the next request loads them again. For a source BBS does not
     * watch — the models a resource pack serves — where a change arrives as one event for all of them
     * rather than as a file the watchdog saw.
     */
    public void forgetFolder(String prefix)
    {
        for (String key : new ArrayList<>(this.models.keySet()))
        {
            if (key.startsWith(prefix))
            {
                this.forget(key);
            }
        }

        /* A model that failed to load is remembered as requested and never retried, so it has to go
         * too, or a pack that arrives later can never be picked up. */
        for (String key : new ArrayList<>(this.requested.keySet()))
        {
            if (key.startsWith(prefix))
            {
                this.requested.remove(key);
            }
        }
    }

    /** Drop a model from the cache so the next request loads it from disk again. */
    private void forget(String key)
    {
        if (key.isEmpty())
        {
            return;
        }

        ModelInstance model;

        synchronized (this.requested)
        {
            this.requested.remove(key);
            model = this.models.remove(key);
        }

        ModelIKRuntime.invalidate(key);
        ModelPhysicsRuntime.invalidate(key);

        if (model != null)
        {
            model.delete();
        }
    }

    /** Create a block-sized textured model in a new asset folder. */
    public boolean createModel(String id)
    {
        Link link = Link.assets(MODELS_PREFIX + id);
        File folder = this.provider.getFile(link);

        if (folder == null || folder.exists() || !folder.mkdirs())
        {
            return false;
        }

        Model model = new Model(this.parser);
        ModelGroup group = new ModelGroup("group");
        ModelCube cube = new ModelCube();
        MapType data = new MapType(false);

        model.textureWidth = NEW_MODEL_TEXTURE;
        model.textureHeight = NEW_MODEL_TEXTURE;

        cube.size.set(NEW_MODEL_CUBE, NEW_MODEL_CUBE, NEW_MODEL_CUBE);
        cube.origin.set(-NEW_MODEL_CUBE / 2F, 0F, -NEW_MODEL_CUBE / 2F);
        cube.setupBoxUV(new Vector2f(0F, 0F), false);
        group.cubes.add(cube);
        model.topGroups.add(group);
        data.put("model", model.toData());

        Pixels pixels = Pixels.fromSize(NEW_MODEL_TEXTURE, NEW_MODEL_TEXTURE);

        try
        {
            pixels.drawRect(0, 0, NEW_MODEL_TEXTURE, NEW_MODEL_TEXTURE, Colors.WHITE);
            PNGEncoder.writeToFile(pixels, new File(folder, "model.png"));
        }
        catch (IOException e)
        {
            e.printStackTrace();

            return false;
        }
        finally
        {
            pixels.delete();
        }

        if (!DataToString.writeSilently(new File(folder, "model.bbs.json"), data, true))
        {
            return false;
        }

        /* A model once asked for under this name and not found is never looked for again. */
        this.forget(id);

        return true;
    }

    public boolean saveModel(ModelInstance instance, List<String[]> renames)
    {
        Link link = instance.getModelFile();
        File file = link == null ? null : this.provider.getFile(link);

        if (file == null || !instance.isEditable() || !(instance.getModel() instanceof Model model))
        {
            return false;
        }

        MapType data = this.readModelFile(file);

        if (data == null)
        {
            return false;
        }

        data.put("model", model.toData());

        if (!renames.isEmpty() && data.has("animations"))
        {
            renameAnimationBones(data.getMap("animations"), renames);
        }

        Path temporary = null;

        try
        {
            Path destination = file.toPath().toAbsolutePath();
            temporary = Files.createTempFile(destination.getParent(), ".bbs-model-", ".tmp");

            if (!DataToString.writeSilently(temporary.toFile(), data, true))
            {
                return false;
            }

            try
            {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
            catch (AtomicMoveNotSupportedException exception)
            {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }

            return true;
        }
        catch (IOException exception)
        {
            System.err.println("Failed to save the model file: " + file);
            return false;
        }
        finally
        {
            if (temporary != null)
            {
                try
                {
                    Files.deleteIfExists(temporary);
                }
                catch (IOException exception)
                {
                    System.err.println("Failed to remove the temporary model file: " + temporary);
                }
            }
        }
    }

    private static void renameAnimationBones(MapType animations, List<String[]> renames)
    {
        for (Map.Entry<String, BaseType> entry : animations)
        {
            if (!entry.getValue().isMap() || !entry.getValue().asMap().has("groups"))
            {
                continue;
            }

            MapType groups = entry.getValue().asMap().getMap("groups");

            for (String[] rename : renames)
            {
                if (groups.has(rename[0]))
                {
                    BaseType part = groups.get(rename[0]);

                    groups.remove(rename[0]);
                    groups.put(rename[1], part);
                }
            }
        }
    }

    private MapType readModelFile(File file)
    {
        try (InputStream stream = Files.newInputStream(file.toPath()))
        {
            return DataToString.mapFromString(IOUtils.readText(stream));
        }
        catch (Exception exception)
        {
            System.err.println("Failed to read the model file before saving it: " + file);
            return null;
        }
    }
}
