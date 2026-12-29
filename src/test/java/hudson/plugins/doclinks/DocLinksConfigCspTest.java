package hudson.plugins.doclinks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.FilePath;
import hudson.model.FreeStyleProject;
import hudson.plugins.doclinks.artifacts.ArtifactsDocLinksConfig;
import hudson.plugins.doclinks.artifacts.ArtifactsDocLinksPublisher;
import java.net.URI;
import java.util.List;
import org.htmlunit.HttpMethod;
import org.htmlunit.Page;
import org.htmlunit.WebRequest;
import org.htmlunit.html.HtmlInput;
import org.htmlunit.html.HtmlPage;
import org.htmlunit.util.NameValuePair;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class DocLinksConfigCspTest {

    @Test
    void docLinksPublisherConfigUsesCspSafeValidationAndRoundTrips(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        j.buildAndAssertSuccess(project);
        FilePath ws = project.getSomeWorkspace();
        assertNotNull(ws);
        ws.child("docs").mkdirs();
        ws.child("docs/index.html").write("<html><body>ok</body></html>", "UTF-8");
        ws.child("alt").mkdirs();
        ws.child("alt/guide.html").write("<html><body>alt</body></html>", "UTF-8");

        project.getPublishersList()
                .add(new DocLinksPublisher(
                        List.of(new Document("Docs", "API docs", "docs", false, "index.html", null))));

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo("job/" + project.getName() + "/configure");

            HtmlInput titleInput = page.querySelector("input[name='doc.title']");
            HtmlInput dirInput = page.querySelector("input[name='doc.directory']");
            HtmlInput fileInput = page.querySelector("input[name='doc.file']");
            assertNotNull(titleInput);
            assertNotNull(dirInput);
            assertNotNull(fileInput);

            assertFalse(dirInput.hasAttribute("onchange"), "Inline onchange attribute violates CSP");
            assertEquals("descriptorByName/DocLinksPublisher/checkTitle", titleInput.getAttribute("checkUrl"));
            assertTrue(titleInput.hasAttribute("checkDependsOn"));
            assertEquals("descriptorByName/DocLinksPublisher/checkDirectory", dirInput.getAttribute("checkUrl"));
            assertTrue(dirInput.hasAttribute("checkDependsOn"));
            assertEquals("descriptorByName/DocLinksPublisher/checkFile", fileInput.getAttribute("checkUrl"));
            assertEquals("doc.directory", fileInput.getAttribute("checkDependsOn"));

            int errorsBefore =
                    page.querySelectorAll(".validation-error-area .error").size();

            // Changing doc.directory should re-trigger doc.file validation via checkDependsOn without inline onchange.
            dirInput.setValueAttribute("alt");
            dirInput.fireEvent("change");
            wc.waitForBackgroundJavaScript(5000);
            var errorsAfter = page.querySelectorAll(".validation-error-area .error");
            assertTrue(errorsAfter.size() > errorsBefore, "Expected new validation error after directory change");
            assertTrue(
                    errorsAfter.stream().anyMatch(e -> e.getTextContent().contains("index.html")),
                    "Expected validation error mentioning missing index.html");
        }

        j.configRoundtrip(project);
        DocLinksPublisher publisher = project.getPublishersList().get(DocLinksPublisher.class);
        assertNotNull(publisher);
        assertEquals(1, publisher.getDocuments().size());
        Document doc = publisher.getDocuments().get(0);
        assertEquals("Docs", doc.getTitle());
        assertEquals("docs", doc.getDirectory());
        assertEquals("index.html", doc.getFile());
    }

    @Test
    void artifactsDocLinksConfigUsesCheckDependsOnWithoutEvalJs(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        project.getPublishersList()
                .add(new ArtifactsDocLinksPublisher(
                        List.of(new ArtifactsDocLinksConfig("HTML Docs", "**/*.zip", "subdir", "index.html"))));

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            HtmlPage page = wc.goTo("job/" + project.getName() + "/configure");
            HtmlInput initialPathInput = page.querySelector("input[name='_.initialPath']");
            assertNotNull(initialPathInput);
            String checkUrl = initialPathInput.getAttribute("checkUrl");
            assertFalse(checkUrl.isEmpty());
            assertTrue(
                    checkUrl.endsWith(
                            "/descriptorByName/hudson.plugins.doclinks.artifacts.ArtifactsDocLinksConfig/checkInitialPath"),
                    "Unexpected checkUrl: " + checkUrl);
            assertFalse(checkUrl.contains("findPreviousFormItem"), "Legacy JS eval checkUrl should not be used");
            assertEquals("artifactsPattern", initialPathInput.getAttribute("checkDependsOn"));
        }
    }

    @Test
    void validationEndpointsAcceptBothCheckDependsOnAndLegacyParams(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        j.buildAndAssertSuccess(project);
        FilePath ws = project.getSomeWorkspace();
        assertNotNull(ws);
        ws.child("docs").mkdirs();
        ws.child("docs/index.html").write("<html><body>ok</body></html>", "UTF-8");

        String jobPrefix = "job/" + project.getName() + "/";
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            for (String descriptorName : List.of("DocLinksPublisher", "DocLinksMavenReporter")) {
                String base = jobPrefix + "descriptorByName/" + descriptorName + "/";

                assertContains(postCheck(j, wc, base + "checkTitle", List.of(new NameValuePair("value", ""))), "error");
                assertEquals(
                        "<div/>", postCheck(j, wc, base + "checkTitle", List.of(new NameValuePair("value", "Docs"))));
                assertEquals(
                        "<div/>", postCheck(j, wc, base + "checkTitle", List.of(new NameValuePair("title", "Docs"))));

                assertEquals(
                        "<div/>",
                        postCheck(j, wc, base + "checkDirectory", List.of(new NameValuePair("value", "docs"))));
                assertEquals(
                        "<div/>", postCheck(j, wc, base + "checkDirectory", List.of(new NameValuePair("dir", "docs"))));
                assertContains(
                        postCheck(j, wc, base + "checkDirectory", List.of(new NameValuePair("value", "missing-dir"))),
                        "error");

                assertEquals(
                        "<div/>",
                        postCheck(
                                j,
                                wc,
                                base + "checkFile",
                                List.of(
                                        new NameValuePair("doc.directory", "docs"),
                                        new NameValuePair("value", "index.html"))));
                assertEquals(
                        "<div/>",
                        postCheck(
                                j,
                                wc,
                                base + "checkFile",
                                List.of(new NameValuePair("dir", "docs"), new NameValuePair("file", "index.html"))));
                assertContains(
                        postCheck(
                                j,
                                wc,
                                base + "checkFile",
                                List.of(
                                        new NameValuePair("doc.directory", "docs"),
                                        new NameValuePair("value", "missing.html"))),
                        "error");
            }
        }
    }

    private static String postCheck(
            JenkinsRule j, JenkinsRule.WebClient wc, String relativePath, List<NameValuePair> params) throws Exception {
        WebRequest req = new WebRequest(URI.create(j.getURL() + relativePath).toURL(), HttpMethod.POST);
        req.setRequestParameters(params);
        wc.addCrumb(req);
        Page response = wc.getPage(req);
        return response.getWebResponse().getContentAsString().trim();
    }

    private static void assertContains(String actual, String substring) {
        assertTrue(actual.contains(substring), "Expected '" + substring + "' in: " + actual);
    }
}
