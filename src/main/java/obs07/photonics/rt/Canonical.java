package obs07.photonics.rt;

// The place where blocks without tile entity are drawn for their model, whatever their real position.
// Many renderers shift, rotate or pick a texture from a hash of the position; drawn at their own place
// every plant would be a different model. This place is chosen so that the vanilla hash gives no shift
// (tall grass, double plants and the mods that copied the formula), and the world is presented to the
// renderer translated, so that neighbours still count.
public final class Canonical {

    public static final int X = 292, Y = 0, Z = 0;

    private Canonical() {}

    // world coordinate behind the coordinate a renderer asks for, when the block at real is drawn at canonical
    public static int toWorld(int asked, int canonical, int real) {
        return asked - canonical + real;
    }
}
