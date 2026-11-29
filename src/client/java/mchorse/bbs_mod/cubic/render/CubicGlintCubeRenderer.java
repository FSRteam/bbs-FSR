package mchorse.bbs_mod.cubic.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import mchorse.bbs_mod.cubic.data.model.Model;
import mchorse.bbs_mod.cubic.data.model.ModelGroup;
import mchorse.bbs_mod.cubic.data.model.ModelCube;
import mchorse.bbs_mod.cubic.data.model.ModelMesh;
import mchorse.bbs_mod.cubic.weld.WeldBinding;
import mchorse.bbs_mod.forms.forms.ModelForm;
import mchorse.bbs_mod.forms.renderers.utils.FormMaterialLevels;
import mchorse.bbs_mod.forms.forms.Form;
import mchorse.bbs_mod.obj.shapes.ShapeKeys;
import mchorse.bbs_mod.utils.MatrixStackUtils;
import mchorse.bbs_mod.utils.colors.Color;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Emits only the bones set to one glint mode, colored by their glint settings, so the CPU
 * render path can draw the effect as a second pass over the model.
 *
 * <p>The VAO path gets a draw call per bone and can simply set uniforms per bone, but this
 * path builds the whole model into a single buffer. Splitting by mode lets each pass carry
 * the one mode its shader run needs.</p>
 */
public class CubicGlintCubeRenderer extends CubicCubeRenderer
{
    private final int mode;
    private ModelForm materialForm;

    public void setMaterialForm(ModelForm form)
    {
        this.materialForm = form;
    }
    private final Set<ModelGroup> restrictTo;
    private final Color previousColor = new Color();
    private final Vector3f viewOrigin = new Vector3f();
    private final Vector3f viewPosition = new Vector3f();
    private final Vector3f transformedNormal = new Vector3f();
    private final Map<ModelGroup, Decoration> decorations = new IdentityHashMap<>();
    private final Vector3f decoratedPosition = new Vector3f();
    private final Vector3f decoratedNormal = new Vector3f();

    /** Captured per group because welded patches emit only after the whole traversal. */
    private record Decoration(Matrix4f position, Matrix3f normal) {}

    public CubicGlintCubeRenderer(int light, int overlay, ShapeKeys shapeKeys, int mode,
        Set<ModelGroup> restrictTo, Vector3f viewOrigin)
    {
        super(light, overlay, null, shapeKeys);

        this.mode = mode;
        this.restrictTo = restrictTo;

        if (viewOrigin != null)
        {
            this.viewOrigin.set(viewOrigin);
        }
    }

    @Override
    public boolean renderGroup(BufferBuilder builder, PoseStack stack, ModelGroup group, Model model)
    {
        boolean selected = group.glintMode == this.mode
            && (this.restrictTo == null || this.restrictTo.contains(group));
        boolean welded = this.welds != null && !this.welds.isEmpty();

        /* An active seam needs both sides' ROOT normals even when its other group
         * has no glint or belongs to another batch. Such neighbors never emit. */
        if (!selected && (!welded || !WeldBinding.hasActiveSeam(this.welds, group)))
        {
            return false;
        }

        /* Additive energySwirl blending ignores the vertex alpha channel, so fold the
         * glint's opacity into RGB. The alpha channel is then left to the geometric edge
         * mask below instead of the user's slider. */
        this.setColor(
            group.glintColor.r * group.glintColor.a,
            group.glintColor.g * group.glintColor.a,
            group.glintColor.b * group.glintColor.a,
            1F);

        /* Vertex color is built as this color times the bone's own tint, which would let a
         * tinted bone wash out its glint. Neutralize the tint for the duration of this
         * bone's vertices so the glint color stands on its own, then put it back — the
         * model renders serially, so nothing else observes the swap. */
        this.previousColor.copy(group.color);
        group.color.set(1F, 1F, 1F, 1F);
        stack.pushPose();
        var previousWelds = this.welds;

        try
        {
            if (this.welds != null && !this.welds.isEmpty())
            {
                if (selected && !group.glintTransform.isDefault())
                {
                    Matrix4f groupFrame = new Matrix4f(stack.last().pose());
                    float determinant = groupFrame.determinant();

                    if (determinant != 0F && Float.isFinite(determinant))
                    {
                        Matrix4f inverseGroup = new Matrix4f(groupFrame).invert();
                        Matrix3f inverseNormal = new Matrix3f(stack.last().normal()).invert();
                        stack.pushPose();

                        try
                        {
                            /* Deform and smooth in ROOT first, then apply the existing
                             * group-local decoration through G * T * inverse(G). */
                            MatrixStackUtils.applyTransform(stack, group.glintTransform);
                            this.decorations.put(group, new Decoration(
                                new Matrix4f(stack.last().pose()).mul(inverseGroup),
                                new Matrix3f(stack.last().normal()).mul(inverseNormal)));
                        }
                        finally
                        {
                            stack.popPose();
                        }
                    }
                    else
                    {
                        /* A collapsed group has no inverse local frame. Retain its
                         * legacy rigid decoration rather than emitting invalid coordinates. */
                        this.welds = null;
                        MatrixStackUtils.applyTransform(stack, group.glintTransform);
                    }
                }
            }
            else
            {
                /* Unwelded immediate vertices retain their existing local decoration. */
                MatrixStackUtils.applyTransform(stack, group.glintTransform);
            }

            return super.renderGroup(builder, stack, group, model);
        }
        finally
        {
            stack.popPose();
            this.welds = previousWelds;
            group.color.copy(this.previousColor);
        }
    }

    @Override
    protected void renderCube(BufferBuilder builder, PoseStack stack, ModelGroup group, ModelCube cube)
    {
        if (FormMaterialLevels.materialVisible(this.materialForm, cube.material)) super.renderCube(builder, stack, group, cube);
    }

    @Override
    protected void renderMesh(BufferBuilder builder, PoseStack stack, Model model, ModelGroup group, ModelMesh mesh)
    {
        if (FormMaterialLevels.materialVisible(this.materialForm, mesh.material)) super.renderMesh(builder, stack, model, group, mesh);
    }

    @Override
    protected void emit(BufferBuilder builder, ModelGroup group, float x, float y, float z,
        float u, float v, Vector3f normal)
    {
        if (this.welds != null && !this.welds.isEmpty()
            && (group.glintMode != this.mode || (this.restrictTo != null && !this.restrictTo.contains(group))))
        {
            return;
        }

        Decoration decoration = this.decorations.get(group);

        if (decoration == null)
        {
            super.emit(builder, group, x, y, z, u, v, normal);
            return;
        }

        decoration.position().transformPosition(this.decoratedPosition.set(x, y, z));
        decoration.normal().transform(this.decoratedNormal.set(normal));
        super.emit(builder, group, this.decoratedPosition.x, this.decoratedPosition.y,
            this.decoratedPosition.z, u, v, this.decoratedNormal);
    }

    @Override
    public void discardPatches()
    {
        super.discardPatches();
        this.decorations.clear();
    }

    @Override
    protected float getVertexAlpha(float x, float y, float z, Vector3f normal)
    {
        if (this.mode != Form.GLINT_EDGE)
        {
            return 1F;
        }

        /* Position, normal, and view origin are expressed in the same emitted-vertex
         * coordinate space. This remains correct whether that space is group-local (VAO
         * edge pass) or PoseStack-baked (immediate path). */
        this.viewPosition.set(this.viewOrigin).sub(x, y, z);
        this.transformedNormal.set(normal);

        if (this.viewPosition.lengthSquared() <= 0.00001F || this.transformedNormal.lengthSquared() <= 0.00001F)
        {
            return 1F;
        }

        this.viewPosition.normalize();
        this.transformedNormal.normalize();

        float facing = Math.abs(this.transformedNormal.dot(this.viewPosition));

        return (float) Math.pow(1F - facing, 2.5F);
    }
}
