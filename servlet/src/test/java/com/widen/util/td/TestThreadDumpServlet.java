package com.widen.util.td;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.servlet.ServletOutputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class TestThreadDumpServlet
{
    @Test
    void servesTheDumpAsUtf8Text() throws Exception {
        ThreadDumpServlet servlet = new ThreadDumpServlet(JvmThreadDump.builder()
                .sampleWindow(Duration.ZERO)
                .customValues(Collections.singletonMap("Owner", "Zoë ✓"))
                .build());
        HttpServletResponse response = mock(HttpServletResponse.class);
        ByteArrayOutputStream written = respondInto(response);

        servlet.doGet(mock(HttpServletRequest.class), response);

        String text = new String(written.toByteArray(), StandardCharsets.UTF_8);
        assertThat(text).contains("Owner: Zoë ✓");
        verify(response).setContentType("text/plain; charset=UTF-8");
        verify(response).setContentLength(written.size());
        assertThat(written.size()).isGreaterThan(text.length());
        verify(response).setHeader("Cache-Control", "no-cache, no-store, must-revalidate, max-age=0");
        verify(response).setHeader("Expires", "Thu, 01 Jan 1970 12:00:00 +0000");
        verify(response).setHeader("X-Accel-Expires", "off");
        verify(response).setHeader("X-Robots-Tag", "noindex, nofollow");
        verify(response, never()).getWriter();
    }

    @Test
    void servesValuesFromASubclassLikeMicas() throws Exception {
        ThreadDumpServlet servlet = new MicaThreadDumpServlet(
                Collections.<String, Object>singletonMap("Region", "us-east-1"), "cheese", "test");

        String body = get(servlet);

        assertThat(body).contains("App: cheese", "Environment: test", "Region: us-east-1",
                "Main Arguments: --app cheese");
    }

    @Test
    void startsTheDumpWithALineOfTheRequestParameters() throws Exception {
        String body = get(new ThreadDumpServlet(zeroWindowDump()));

        String[] lines = body.split(System.lineSeparator(), 4);
        assertThat(lines[0])
                .isEqualTo("Options: ?window=0-30 &frames=all &group=same-stack|neighbors|none &profile=cpu|wall");
        assertThat(lines[1]).isEmpty();
        assertThat(lines[2]).startsWith("              Findings: ");
    }

    @Test
    void servesThePlatformDumpByDefault() throws Exception {
        assertThat(get(new ThreadDumpServlet(), "0", null)).contains("Thread Count: ");
    }

    @Test
    void buildsADumpWithTheRequestedWindowAndFrames() {
        JvmThreadDump dump = zeroWindowDump();

        JvmThreadDump windowOnly = ThreadDumpServlet.forRequest(dump, "5", null, null);
        assertThat(windowOnly.sampleWindow()).isEqualTo(Duration.ofSeconds(5));
        assertThat(windowOnly.allFrames()).isFalse();

        JvmThreadDump framesOnly = ThreadDumpServlet.forRequest(dump, null, "all", null);
        assertThat(framesOnly.allFrames()).isTrue();
        assertThat(framesOnly.sampleWindow()).isEqualTo(Duration.ZERO);

        JvmThreadDump both = ThreadDumpServlet.forRequest(dump, "0", "all", null);
        assertThat(both.sampleWindow()).isEqualTo(Duration.ZERO);
        assertThat(both.allFrames()).isTrue();

        assertThat(ThreadDumpServlet.forRequest(dump, null, null, null)).isSameAs(dump);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "31", "1.5", "abc", "", "+5", "99999999999"})
    void rejectsABadWindow(String window) {
        assertThatThrownBy(() -> ThreadDumpServlet.forRequest(zeroWindowDump(), window, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("window must be a whole number of seconds from 0 to 30");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "30", "07"})
    void acceptsWindowsFromZeroToThirty(String window) {
        JvmThreadDump dump = ThreadDumpServlet.forRequest(zeroWindowDump(), window, null, null);

        assertThat(dump.sampleWindow()).isEqualTo(Duration.ofSeconds(Long.parseLong(window)));
    }

    @Test
    void rejectsFramesOtherThanAll() {
        assertThatThrownBy(() -> ThreadDumpServlet.forRequest(zeroWindowDump(), null, "some", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("frames must be all");
    }

    @ParameterizedTest
    @CsvSource({"same-stack,SAME_STACK,NONE", "neighbors,NEIGHBORS,NONE", "none,NONE,SAME_STACK"})
    void buildsADumpWithTheRequestedGrouping(String group, ThreadGrouping expected, ThreadGrouping built) {
        JvmThreadDump dump = JvmThreadDump.builder().sampleWindow(Duration.ZERO).threadGrouping(built).build();

        assertThat(ThreadDumpServlet.forRequest(dump, null, null, group).threadGrouping()).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NONE", "same_stack", ""})
    void rejectsAnUnknownGrouping(String group) {
        assertThatThrownBy(() -> ThreadDumpServlet.forRequest(zeroWindowDump(), null, null, group))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("group must be same-stack, neighbors, or none");
    }

    @ParameterizedTest
    @CsvSource({"cpu, CPU", "wall, WALL", ","})
    void parsesTheProfileMode(String profile, ProfileMode expected) {
        assertThat(ThreadDumpServlet.parseProfile(profile)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CPU", "fast", ""})
    void rejectsAnUnknownProfile(String profile) {
        assertThatThrownBy(() -> ThreadDumpServlet.parseProfile(profile))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("profile must be cpu or wall");
    }

    @ParameterizedTest
    @CsvSource({", 5", "1, 1", "30, 30"})
    void picksTheProfileWindow(String window, String expected) {
        assertThat(ThreadDumpServlet.profileWindow(window)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "31", "abc"})
    void rejectsAProfileWindowOutsideOneToThirty(String window) {
        assertThatThrownBy(() -> ThreadDumpServlet.profileWindow(window))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("profile needs a window of 1 to 30 seconds");
    }

    @Test
    void servesAProfileWhateverTheGroupAndReleasesItsPermitBeforeWriting() throws Exception {
        HttpServletResponse response = mock(HttpServletResponse.class);
        ByteArrayOutputStream written = new ByteArrayOutputStream();
        List<Integer> permitsWhileWriting = new ArrayList<>();
        when(response.getOutputStream()).thenReturn(new ServletOutputStream()
        {
            @Override
            public void write(int b) {
                permitsWhileWriting.add(ThreadDumpServlet.PROFILES.availablePermits());
                written.write(b);
            }
        });

        new ThreadDumpServlet().doGet(requestWith("1", null, "bogus", "wall"), response);

        assertThat(new String(written.toByteArray(), StandardCharsets.UTF_8))
                .startsWith("profile: wall window=1.0s interval=20ms");
        verify(response).setContentType("text/plain; charset=UTF-8");
        assertThat(permitsWhileWriting).containsOnly(1);
        assertThat(ThreadDumpServlet.PROFILES.availablePermits()).isEqualTo(1);
    }

    @Test
    void answers429ToAProfileWhileAnotherRunsButStillServesDumps() throws Exception {
        ThreadDumpServlet servlet = new ThreadDumpServlet(zeroWindowDump());
        HttpServletResponse response = mock(HttpServletResponse.class);
        ByteArrayOutputStream written = respondInto(response);

        assertThat(ThreadDumpServlet.PROFILES.tryAcquire(5, TimeUnit.SECONDS)).isTrue();
        try {
            servlet.doGet(requestWith("1", null, null, "cpu"), response);

            assertThat(get(servlet, "0", null)).contains("Thread Count: ");
        }
        finally {
            ThreadDumpServlet.PROFILES.release();
        }
        verify(response).setStatus(429);
        assertThat(new String(written.toByteArray(), StandardCharsets.UTF_8))
                .isEqualTo("a profile is already running; try again when it ends");
    }

    @Test
    void servesTheRequestedDump() throws Exception {
        ThreadDumpServlet servlet = new ThreadDumpServlet(JvmThreadDump.builder().build());

        assertThat(get(servlet, "0", "all")).contains("not sampled");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "31|||window must be a whole number of seconds from 0 to 30",
            "|all||group must be same-stack, neighbors, or none",
            "||fast|profile must be cpu or wall",
            "0||cpu|profile needs a window of 1 to 30 seconds"})
    void answers400WithTheMessageForABadParameter(String window, String group, String profile, String message)
            throws Exception {
        HttpServletResponse response = mock(HttpServletResponse.class);
        ByteArrayOutputStream written = respondInto(response);

        new ThreadDumpServlet(zeroWindowDump()).doGet(requestWith(window, null, group, profile), response);

        verify(response).setStatus(400);
        verify(response).setContentType("text/plain; charset=UTF-8");
        assertThat(new String(written.toByteArray(), StandardCharsets.UTF_8)).isEqualTo(message);
        verify(response).setContentLength(written.size());
        verify(response).setHeader("Cache-Control", "no-cache, no-store, must-revalidate, max-age=0");
        verify(response).setHeader("Expires", "Thu, 01 Jan 1970 12:00:00 +0000");
        verify(response).setHeader("X-Accel-Expires", "off");
        verify(response).setHeader("X-Robots-Tag", "noindex, nofollow");
    }

    @Test
    void letsAFailureInsideGenerateEscapeInsteadOfAnswering400() {
        JvmSources failing = mock(JvmSources.class, invocation -> {
            throw new IllegalArgumentException("internal defect");
        });
        ThreadDumpServlet servlet = new ThreadDumpServlet(
                JvmThreadDump.builder().jvmSources(failing).sampleWindow(Duration.ZERO).build());
        HttpServletResponse response = mock(HttpServletResponse.class);

        assertThatThrownBy(() -> servlet.doGet(requestWith(null, null, null, null), response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("internal defect");
        verify(response, never()).setStatus(400);
    }

    private static JvmThreadDump zeroWindowDump() {
        return JvmThreadDump.builder().sampleWindow(Duration.ZERO).build();
    }

    private static HttpServletRequest requestWith(String window, String frames, String group, String profile) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("window")).thenReturn(window);
        when(request.getParameter("frames")).thenReturn(frames);
        when(request.getParameter("group")).thenReturn(group);
        when(request.getParameter("profile")).thenReturn(profile);
        return request;
    }

    private static String get(ThreadDumpServlet servlet) throws Exception {
        return get(servlet, null, null);
    }

    private static String get(ThreadDumpServlet servlet, String window, String frames) throws Exception {
        HttpServletResponse response = mock(HttpServletResponse.class);
        ByteArrayOutputStream written = respondInto(response);

        servlet.doGet(requestWith(window, frames, null, null), response);

        return new String(written.toByteArray(), StandardCharsets.UTF_8);
    }

    private static ByteArrayOutputStream respondInto(HttpServletResponse response) throws IOException {
        ByteArrayOutputStream written = new ByteArrayOutputStream();
        when(response.getOutputStream()).thenReturn(new ServletOutputStream()
        {
            @Override
            public void write(int b) {
                written.write(b);
            }
        });
        return written;
    }

    static class MicaThreadDumpServlet extends ThreadDumpServlet
    {
        MicaThreadDumpServlet(Map<String, Object> contribution, String appName, String env) {
            super(JvmThreadDump.builder()
                    .sampleWindow(Duration.ZERO)
                    .mainArguments(Arrays.asList("--app", appName))
                    .customValues(values(contribution, appName, env))
                    .build());
        }

        private static Map<String, Object> values(Map<String, Object> contribution, String appName, String env) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("App", appName);
            values.put("Environment", env);
            values.putAll(contribution);
            return values;
        }
    }
}
