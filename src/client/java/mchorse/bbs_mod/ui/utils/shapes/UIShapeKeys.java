package mchorse.bbs_mod.ui.utils.shapes;

import mchorse.bbs_mod.obj.shapes.ShapeKeys;
import mchorse.bbs_mod.ui.UIKeys;
import mchorse.bbs_mod.ui.framework.elements.UIElement;
import mchorse.bbs_mod.ui.framework.elements.input.UITrackpad;
import mchorse.bbs_mod.ui.framework.elements.input.list.UIStringList;
import mchorse.bbs_mod.ui.framework.elements.utils.UILabel;
import mchorse.bbs_mod.ui.utils.UI;
import mchorse.bbs_mod.ui.utils.presets.UIDataContextMenu;
import mchorse.bbs_mod.utils.pose.ShapeKeysManager;

import java.util.Set;

public class UIShapeKeys extends UIElement
{
    public UILabel title;
    public UIStringList list;
    public UITrackpad value;

    private String group = "";
    private ShapeKeys shapeKeys;

    public UIShapeKeys()
    {
        this.list = new UIStringList((l) -> this.pick(l.isEmpty() ? null : l.get(0), false));
        this.list.multi().background().h(this.list.scroll.scrollItemSize * 6);
        this.list.cancelScrollEdge();
        this.list.context(() -> new UIDataContextMenu(ShapeKeysManager.INSTANCE, group, () -> this.shapeKeys.toData(), (data) ->
        {
            String current = this.list.getCurrentFirst();

            this.changedShapeKeys(() -> this.shapeKeys.fromData(data));
            this.pick(current, false);
        }).tooltips("_CopyShapeKeys",
            UIKeys.SHAPE_KEYS_CONTEXT_COPY,
            UIKeys.SHAPE_KEYS_CONTEXT_PASTE,
            UIKeys.SHAPE_KEYS_CONTEXT_RESET,
            UIKeys.SHAPE_KEYS_CONTEXT_SAVE,
            UIKeys.SHAPE_KEYS_CONTEXT_NAME
        ));
        this.value = new UITrackpad((v) -> this.setValue(v.floatValue()));
        this.title = UI.label(UIKeys.SHAPE_KEYS_TITLE);

        this.column().vertical().stretch();

        this.add(this.title, this.list, this.value);
    }

    public void setShapeKeys(String group, Set<String> keys, ShapeKeys shapeKeys)
    {
        this.group = group;
        this.shapeKeys = shapeKeys;

        this.list.clear();
        this.list.add(keys);
        this.list.sort();

        boolean hasKeys = !this.list.getList().isEmpty();

        this.value.setVisible(hasKeys);

        if (hasKeys)
        {
            this.pick(this.list.getList().get(0), true);
        }
    }

    protected void changedShapeKeys(Runnable runnable)
    {
        if (runnable != null)
        {
            runnable.run();
        }
    }

    public ShapeKeys getShapeKeys()
    {
        return this.shapeKeys;
    }

    public void updateShapeKeys(ShapeKeys shapeKeys)
    {
        this.shapeKeys = shapeKeys;
        String current = this.list.getCurrentFirst();

        if (current != null) this.pick(current, false);
    }

    protected void setValue(float v)
    {
        for (String key : this.list.getCurrent())
        {
            this.shapeKeys.shapeKeys.put(key, v);
        }
    }

    private void pick(String key, boolean select)
    {
        this.value.setEnabled(key != null);
        this.value.setValue(key == null ? 0F : this.shapeKeys.shapeKeys.getOrDefault(key, 0F));

        if (select)
        {
            this.list.setCurrentScroll(key);
        }
    }
}
