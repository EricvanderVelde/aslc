package asl.lsp;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.eclipse.lsp4j.CompletionOptions;
import org.eclipse.lsp4j.DidChangeConfigurationParams;
import org.eclipse.lsp4j.DidChangeWatchedFilesParams;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.RenameOptions;
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.ServerInfo;
import org.eclipse.lsp4j.TextDocumentSyncKind;
import org.eclipse.lsp4j.launch.LSPLauncher;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.LanguageClientAware;
import org.eclipse.lsp4j.services.LanguageServer;
import org.eclipse.lsp4j.services.WorkspaceService;

/** Connection and lifecycle; the language features are in {@link AslDocumentService}. */
public final class AslLanguageServer implements LanguageServer, LanguageClientAware {
    private final AslDocumentService documents = new AslDocumentService();
    private final CompletableFuture<Integer> exitCode = new CompletableFuture<>();
    private volatile boolean shutdown;

    /** Serves until the client sends exit or closes the connection. Returns the exit code of the process. */
    public static int run(InputStream in, OutputStream out) throws Exception {
        AslLanguageServer server = new AslLanguageServer();
        var launcher = LSPLauncher.createServerLauncher(server, in, out);
        server.connect(launcher.getRemoteProxy());
        var listening = launcher.startListening();
        Thread.ofVirtual().start(() -> {
            try {
                listening.get();
            } catch (Exception e) {
                // The connection is gone either way.
            }
            server.exit();
        });
        return server.exitCode.get();
    }

    @Override
    public void connect(LanguageClient client) {
        documents.connect(client);
    }

    @Override
    public CompletableFuture<InitializeResult> initialize(InitializeParams params) {
        var textDocument = params.getCapabilities() == null ? null : params.getCapabilities().getTextDocument();
        var completion = textDocument == null ? null : textDocument.getCompletion();
        var item = completion == null ? null : completion.getCompletionItem();
        documents.setSnippetSupport(item != null && Boolean.TRUE.equals(item.getSnippetSupport()));

        ServerCapabilities capabilities = new ServerCapabilities();
        capabilities.setTextDocumentSync(TextDocumentSyncKind.Full);
        capabilities.setCompletionProvider(new CompletionOptions(false, List.of("{", ".", ">", "%", "$", " ", ":")));
        capabilities.setHoverProvider(true);
        capabilities.setDefinitionProvider(true);
        capabilities.setReferencesProvider(true);
        capabilities.setDocumentHighlightProvider(true);
        capabilities.setDocumentSymbolProvider(true);
        capabilities.setFoldingRangeProvider(true);
        capabilities.setRenameProvider(new RenameOptions(true));
        capabilities.setSemanticTokensProvider(new SemanticTokensWithRegistrationOptions(SemanticTokenEncoder.LEGEND, true));
        return CompletableFuture.completedFuture(new InitializeResult(capabilities, new ServerInfo("aslc")));
    }

    @Override
    public CompletableFuture<Object> shutdown() {
        shutdown = true;
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public void exit() {
        exitCode.complete(shutdown ? 0 : 1);
    }

    @Override
    public AslDocumentService getTextDocumentService() {
        return documents;
    }

    @Override
    public WorkspaceService getWorkspaceService() {
        return new WorkspaceService() {
            @Override
            public void didChangeConfiguration(DidChangeConfigurationParams params) {}

            @Override
            public void didChangeWatchedFiles(DidChangeWatchedFilesParams params) {
                documents.updateAll();
            }
        };
    }
}
