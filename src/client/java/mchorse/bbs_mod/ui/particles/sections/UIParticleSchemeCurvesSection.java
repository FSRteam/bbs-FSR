package mchorse.bbs_mod.ui.particles.sections;

import mchorse.bbs_mod.l10n.keys.IKey;
import mchorse.bbs_mod.math.molang.MolangParser;
import mchorse.bbs_mod.particles.ParticleCurve;
import mchorse.bbs_mod.particles.ParticleScheme;
import mchorse.bbs_mod.particles.components.appearance.ParticleComponentAppearanceBillboard;
import mchorse.bbs_mod.ui.UIKeys;
import mchorse.bbs_mod.ui.framework.elements.UIElement;
import mchorse.bbs_mod.ui.framework.elements.buttons.UIIcon;
import mchorse.bbs_mod.ui.particles.UIParticleSchemePanel;
import mchorse.bbs_mod.ui.particles.utils.UICurveEditor;
import mchorse.bbs_mod.ui.utils.UI;
import mchorse.bbs_mod.ui.utils.icons.Icons;

import java.util.Map;

public class UIParticleSchemeCurvesSection extends UIParticleSchemeSection
{
    private static final String FIRST_CURVE = "curve1";
    private static final String SIZE_CURVE = "variable.psize";
    private static final String DEFAULT_SIZE = "0.12 * " + SIZE_CURVE;

    private ParticleCurve sizeReplacement;
    public UIElement curves;
    public UIIcon add;

    public UIParticleSchemeCurvesSection(UIParticleSchemePanel parent)
    {
        super(parent);

        this.curves = UI.column();
        this.add = new UIIcon(Icons.ADD, (b) -> this.addCurve());
        this.add.tooltip(UIKeys.SNOWSTORM_CURVES_ADD);

        this.fields.add(this.curves, this.add);
    }

    private void addCurve()
    {
        String name = this.scheme.curves.isEmpty() && this.usesDefaultSize() ? SIZE_CURVE : FIRST_CURVE;
        int i = 2;

        while (this.scheme.curves.containsKey(name))
        {
            name = "curve" + (i++);
        }

        MolangParser parser = this.scheme.parser;
        ParticleCurve curve = new ParticleCurve();
        UICurveEditor curveEditor = new UICurveEditor(this);

        if (this.scheme.curves.size() == 1 && this.scheme.curves.containsKey(SIZE_CURVE)
            && this.usesDefaultSize())
        {
            this.sizeReplacement = curve;
        }

        try
        {
            curve.input = parser.parseExpression("variable.particle_age");
            curve.range = parser.parseExpression("variable.particle_lifetime");
        }
        catch (Exception e)
        {
            e.printStackTrace();
        }

        curve.variable = parser.getOrCreateVariable(name);
        this.scheme.curves.put(name, curve);

        curveEditor.fill(curve);
        this.curves.add(curveEditor);
        this.editor.resize();
        this.dirty();
    }

    private boolean usesDefaultSize()
    {
        ParticleComponentAppearanceBillboard billboard = this.scheme.get(ParticleComponentAppearanceBillboard.class);

        return billboard != null && DEFAULT_SIZE.equals(billboard.sizeW.toString()) && DEFAULT_SIZE.equals(billboard.sizeH.toString());
    }

    public void restoreDefaultSizeBinding(String removedName)
    {
        /* Only reuse the new curve when replacing the template's sole size curve. */
        if (SIZE_CURVE.equals(removedName) && this.scheme.curves.size() == 1 && this.sizeReplacement != null
            && this.scheme.curves.get(FIRST_CURVE) == this.sizeReplacement && this.usesDefaultSize())
        {
            this.scheme.curves.remove(FIRST_CURVE);
            this.sizeReplacement.variable.set(0);
            this.sizeReplacement.variable = this.scheme.parser.getOrCreateVariable(SIZE_CURVE);
            this.scheme.curves.put(SIZE_CURVE, this.sizeReplacement);
            this.setScheme(this.scheme);
        }
        else if (!this.scheme.curves.containsKey(FIRST_CURVE))
        {
            this.sizeReplacement = null;
        }
    }

    @Override
    public IKey getTitle()
    {
        return UIKeys.SNOWSTORM_CURVES_TITLE;
    }

    @Override
    public void setScheme(ParticleScheme scheme)
    {
        super.setScheme(scheme);

        this.sizeReplacement = null;
        this.curves.removeAll();

        for (Map.Entry<String, ParticleCurve> entry : scheme.curves.entrySet())
        {
            UICurveEditor curve = new UICurveEditor(this);

            curve.fill(entry.getValue());
            this.curves.add(curve);
        }
    }
}