# Fire Bluetooth

Gerenciador de Bluetooth para Fire TV, feito para o controle remoto. Lista os aparelhos pareados, conecta e desconecta fones, busca e pareia novos e esquece pareados. Tem um botão "Bluetooth da Amazon" como plano B.

## Como compilar sem Android Studio

1. Crie um repositório **público** novo no GitHub (por exemplo `FireBluetooth`).
2. Descompacte este zip e envie todo o conteúdo para o repositório (Add file > Upload files, arrastando as pastas). A pasta `.github` é oculta: se ela não subir, use Add file > Create new file, digite `.github/workflows/build.yml` como nome e cole o conteúdo do arquivo `build.yml` do zip.
3. Aba **Actions**: o workflow "Build APK" roda sozinho a cada envio (leva uns 3 a 5 minutos). Se não rodar, clique nele e em "Run workflow".
4. Quando ficar verde, o APK estará em Releases > "Última versão".

## Instalar no Fire TV

No Downloader, digite a URL (troque SEU_USUARIO e SEU_REPO):

```
https://github.com/SEU_USUARIO/SEU_REPO/releases/download/latest/FireBluetooth.apk
```

Instale. O app "Bluetooth" aparece na lista de apps e pode ser colocado no Monet.

## Uso

- **OK** em um aparelho pareado: conecta ou desconecta o áudio.
- **OK** em um aparelho novo (depois de "Buscar novos"): pareia.
- **Segurar OK** ou botão **Menu**: conectar, desconectar ou esquecer.
- A busca pede permissão de localização na primeira vez (exigência do Android).

## Observações

- A conexão de áudio usa métodos ocultos do Android por reflection. Se o Fire OS bloquear, o pareamento continua funcionando e o botão "Bluetooth da Amazon" abre as configurações do sistema.
- O APK é de debug (assinado com a chave de debug), suficiente para sideload.
