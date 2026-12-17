package dev.silverhorn.fca.seamless.bitbucket.comments.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BitbucketRepoContextResolverTest {

    private fun parse(url: String) = BitbucketRepoContextResolver.parseRemoteUrl(url)

    private fun assertCtx(url: String, server: String, key: String, slug: String) {
        val ctx = parse(url)
        assertEquals(BitbucketRepoContext(server, key, slug), ctx, "for remote '$url'")
    }

    // ── HTTP(S) ─────────────────────────────────────────────────────────────

    @Test
    fun `https scm remote`() =
        assertCtx("https://bitbucket.example.com/scm/PROJ/my-repo.git", "https://bitbucket.example.com", "PROJ", "my-repo")

    @Test
    fun `https scm remote with user info, port and context path`() =
        assertCtx("https://jdoe@bitbucket.example.com:8443/bitbucket/scm/proj/my-repo.git", "https://bitbucket.example.com:8443/bitbucket", "PROJ", "my-repo")

    @Test
    fun `https default port is dropped`() =
        assertCtx("https://bitbucket.example.com:443/scm/PROJ/repo.git", "https://bitbucket.example.com", "PROJ", "repo")

    @Test
    fun `http remote with credentials does not leak them`() =
        assertCtx("http://user:secret@host.local:7990/scm/ABC/repo", "http://host.local:7990", "ABC", "repo")

    @Test
    fun `https projects repos browse url`() =
        assertCtx("https://bitbucket.example.com/projects/PROJ/repos/my-repo/browse", "https://bitbucket.example.com", "PROJ", "my-repo")

    @Test
    fun `https personal repository`() =
        assertCtx("https://host/users/jdoe/repos/dotfiles", "https://host", "~jdoe", "dotfiles")

    @Test
    fun `repo slug containing dots`() =
        assertCtx("https://host/scm/PROJ/my.lib.repo.git", "https://host", "PROJ", "my.lib.repo")

    // ── SSH ─────────────────────────────────────────────────────────────────

    @Test
    fun `ssh remote with port drops ssh port`() =
        assertCtx("ssh://git@bitbucket.example.com:7999/proj/my-repo.git", "https://bitbucket.example.com", "PROJ", "my-repo")

    @Test
    fun `ssh remote without user and port`() =
        assertCtx("ssh://bitbucket.example.com/PROJ/my-repo.git", "https://bitbucket.example.com", "PROJ", "my-repo")

    @Test
    fun `ssh remote with other user and personal project`() =
        assertCtx("ssh://jdoe@host:7999/~jdoe/repo.git", "https://host", "~jdoe", "repo")

    @Test
    fun `ssh remote with upper case scheme and host`() =
        assertCtx("SSH://git@Bitbucket.Example.COM:7999/proj/repo.git", "https://bitbucket.example.com", "PROJ", "repo")

    @Test
    fun `ssh remote with trailing slash and dotted slug`() =
        assertCtx("ssh://git@host:7999/proj/my.repo.git/", "https://host", "PROJ", "my.repo")

    @Test
    fun `scp style remote`() =
        assertCtx("git@bitbucket.example.com:PROJ/my-repo.git", "https://bitbucket.example.com", "PROJ", "my-repo")

    @Test
    fun `scp style remote without user`() =
        assertCtx("bitbucket.example.com:proj/repo", "https://bitbucket.example.com", "PROJ", "repo")

    // ── Negative cases ──────────────────────────────────────────────────────

    @Test
    fun `github remotes are ignored`() {
        assertNull(parse("https://github.com/org/repo.git"))
        assertNull(parse("git@github.com:org/repo.git"))
        assertNull(parse("ssh://git@github.com/org/repo.git"))
    }

    @Test
    fun `bitbucket cloud is ignored`() = assertNull(parse("git@bitbucket.org:team/repo.git"))

    @Test
    fun `local paths are ignored`() {
        assertNull(parse("C:/repos/foo/bar"))
        assertNull(parse("/home/me/repos/foo"))
        assertNull(parse("file:///home/me/repos/foo"))
    }

    @Test
    fun `http url without bitbucket path is ignored`() = assertNull(parse("https://git.example.com/foo/bar.git"))

    @Test
    fun `hostOf extracts lower-cased host`() {
        assertEquals("bitbucket.example.com", BitbucketRepoContextResolver.hostOf("https://Bitbucket.Example.com:8443/bb"))
    }
}
