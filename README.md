# Órbita

## Instalar
Envie o arquivo o arquivo .apk para o celular, tablet ou TV e toque nele.
Na primeira vez, toque em Permitir e ligue "Acesso a todos os arquivos".

## Pasta oculta (Reservado)
- Abrir: faça o gesto de pinça (junte dois dedos) na tela. Na TV, segure OK no nome no alto da tela.
- Na primeira vez você cria uma senha. Depois abre com a digital ou com a senha. Não há como recuperar a senha.
- Ocultar: segure o dedo num arquivo, marque o que quiser e toque em Ocultar.
- Tirar de lá: marque e toque em Mostrar.
- Apagar o app sem marcar "manter os dados", ou limpar os dados dele, APAGA as pastas ocultas.

## Pendrive e cartão SD
- Aparecem na tela inicial quando conectados. Dá para copiar, mover e ocultar (Reservado).

- Abrir ao conectar (vem ligado; menu ⋮ para desligar): ao conectar um pendrive, o Android pergunta se abre com o Órbita;
  marque "sempre" e ele passa a abrir direto na pasta do pendrive. Com o Órbita já na tela, abre sem perguntar.
  Para cartão de memória com o app fechado, ainda é preciso "Sobrepor a outros apps" (no HyperOS, também início automático).

## Nuvem
- Várias contas de Google Drive (as do aparelho), Nextcloud e TrueNAS/WebDAV. Sair: menu ⋮.
- TrueNAS: pelo app WebDAV, com HTTPS. Certificado próprio pede confirmação e fica fixado. SMB não é suportado.
- No menu ⋮, "Exibir como": Lista, Ícones ou Miniaturas (Nextcloud e Google Drive).
- Nextcloud: endereço (https), usuário e senha de app. As pastas abrem dentro do Órbita. Copia, move, renomeia e apaga (no TrueNAS não há lixeira).
- Google Drive: abre dentro do Órbita (copiar, mover, renomear, apagar para a lixeira). Precisa do cadastro
  no Google Cloud: API do Drive ativada e cliente OAuth "Android" com o pacote br.com.orbita.app e o SHA-1 da chave.
  Documentos do Google baixam como PDF e, ao mover para o aparelho, o original fica no Drive.
- OneDrive: pelo app oficial; "Pegar arquivos" copia para Downloads/Órbita. Para enviar, marque e toque em Enviar.

## WhatsApp
- Reservado, menu ⋮, "Buscar no WhatsApp": mostra o WhatsApp do mesmo espaço onde o Órbita está.
- WhatsApp duplicado: tente ativar o Órbita em "Apps duplos" do HyperOS, ou compartilhe do WhatsApp para o Órbita.
  Nenhum dos dois caminhos foi testado num aparelho.

## Limpeza e ZIP
- Análise: Arquivos grandes, Repetidos (só as cópias a mais) e APKs já instalados.
- ZIP: toque para extrair; marque e use Mais, "Compactar em ZIP". ZIP com senha não é suportado.

## Chaves
A pasta chaves assina o app. Guarde, não envie para ninguém e não coloque no GitHub.
