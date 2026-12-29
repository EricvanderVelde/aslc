const vscode = require('vscode');
const { LanguageClient } = require('vscode-languageclient/node');

let client;

exports.activate = () => {
  const command = vscode.workspace.getConfiguration('asl').get('compilerPath');
  client = new LanguageClient('asl', 'ASL', { command, args: ['lsp'] }, {
    documentSelector: [{ language: 'asl' }, { language: 'slm' }, { language: 'slb' }],
    // Models that are not open can change too.
    synchronize: { fileEvents: vscode.workspace.createFileSystemWatcher('**/*.slm') },
  });
  return client.start();
};

exports.deactivate = () => client?.stop();
