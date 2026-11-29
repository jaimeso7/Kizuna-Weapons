package net.pglol.katamod.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.pglol.kata.client.PixelFont;
import net.pglol.kata.client.Ui;
import org.lwjgl.glfw.GLFW;

/** Adding a friend by their Minecraft name: one line to type it on, Enter sends the request. */
public final class AddFriendScreen extends Screen {
    private final Screen back;
    private TextFieldWidget field;

    public AddFriendScreen(Screen back) {
        super(Text.literal("Add a friend"));
        this.back = back;
    }

    @Override
    protected void init() {
        field = new TextFieldWidget(textRenderer, width / 2 - 80, height / 2 - 6, 160, 14, Text.literal("Name"));
        field.setMaxLength(16);
        field.setDrawsBackground(false);
        field.setEditableColor(0xF2ECE0);
        addDrawableChild(field);
        setInitialFocus(field);
    }

    @Override
    public void render(DrawContext c, int mx, int my, float d) {
        c.fill(0, 0, width, height, 0xB0060608);
        int x = width / 2 - 92, y = height / 2 - 30;
        c.fill(x, y, x + 184, y + 52, 0xF00F1012);
        c.fill(x, y, x + 2, y + 52, 0xFFC8342B);
        PixelFont.draw(c, "ADD A FRIEND", x + 12, y + 8, 1, 1.6f, Ui.alpha(0xE0A64A, 1));
        c.fill(width / 2 - 82, height / 2 + 9, width / 2 + 82, height / 2 + 10, 0x66F2ECE0);
        super.render(c, mx, my, d);
        String hint = "ENTER  SEND     ESC  BACK";
        PixelFont.draw(c, hint, width / 2f - PixelFont.width(hint, 1, 1.5f) / 2, y + 40, 1, 1.5f, 0xFF8E887C);
    }

    @Override
    public void renderBackground(DrawContext c, int mx, int my, float d) {
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            String n = field.getText().trim();
            if (n.matches("[A-Za-z0-9_]{3,16}")) SocialPanel.act("add", "name", n);
            close();
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public void close() {
        if (client != null) client.setScreen(back);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
