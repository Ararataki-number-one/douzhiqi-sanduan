package io.github.oviron.libmihomo;

public interface TunInterface {
    void protect(int fd);

    String resolverProcess(int protocol, String source, String target, int uid);
}
