package hotswap.modrinth;

/** Where progress messages go (in the game, one chat line each; in the tests, a list). */
public interface Reporter {
    void line(String text);
}
