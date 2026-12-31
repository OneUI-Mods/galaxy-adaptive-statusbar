# Galaxy Adaptive Bar

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · **Português (Brasil)** · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

Galaxy Adaptive Bar é um módulo Vector que alterna o texto e os ícones da barra de status de dispositivos Galaxy entre preto e branco conforme o fundo, mantendo a leitura nítida.

As telas de configuração mantêm todos os recursos anteriores com layout e cores padronizados em Material 3. No Android 16 ou superior, as opções ficam organizadas em quatro abas: **Cores**, **Exibição e movimento**, **Status** e **Sobre**.

**Desative “Ativar Galaxy Adaptive Bar” no topo de qualquer aba para restaurar a barra de status original.** Suas preferências são preservadas; basta reativar para editar **Cores** e **Exibição e movimento** novamente.

## Requisitos

Requer Android 15 (`minSdk 35`) ou superior e tem como alvo o Android 17 (`targetSdk 37`). É necessário um dispositivo Galaxy 64 bits com root (`arm64-v8a`) e uma versão do Vector compatível com libxposed API 102.

| Sistema | Recursos disponíveis |
| --- | --- |
| Android 15 / One UI 7 | Correção de ícones de notificação. Exibe três abas: Cores, Status e Sobre. |
| Android 16 / One UI 8 | Cores adaptáveis, correção de ícones de notificação, controle da porcentagem da bateria e acompanhamento de animações da Tela inicial da One UI |
| Android 17 / One UI 9 | Todos os recursos do Android 16, além de exibição durante a animação de carregamento, movimento com indicadores de câmera/microfone e espaçamento da velocidade de rede |

## Instalação e atualizações

1. Instale o APK de lançamento assinado pelo [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) ou em [GitHub Releases](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/releases). Atualizar por cima mantém suas configurações.
2. Ative o módulo no Vector e selecione SystemUI e Tela inicial da One UI (na One UI 7, apenas SystemUI).
3. Após instalar ou atualizar, abra o app uma vez e recarregue os alvos selecionados. Você pode usar o [Galaxy Reload](https://github.com/OneUI-Mods/galaxy-reload) para a SystemUI. Pode ser necessário desbloquear o aparelho depois.
4. Ative a chave principal acima das abas. Alterações comuns entram em vigor sem recarregar.

Se algum recurso parar de funcionar após uma atualização do sistema ou do app alvo, abra o Galaxy Adaptive Bar, aguarde o preparo terminar e reabra o app afetado. Nenhum outro app do OneUI Mods é obrigatório.

## Cores

Na One UI 7, escolha aqui entre **Letras do nome do app** ou **Ícone monocromático** para corrigir ícones de notificação. No Android 16 ou superior, essa opção fica em **Exibição e movimento**.

No Android 16+, toque na prévia para abrir fundos de teste (branco, preto, dividido ou listrado) e verificar o relógio e os ícones reais.

- **Por caractere** (padrão): cada caractere da data e da hora se adapta ao fundo logo atrás dele.
- **Por parte**: aplica uma cor para a data e outra para a hora; se o formato não tiver separação reconhecível, usa uma cor única.
- **Automático**: alterna para cor por caractere apenas onde melhora a legibilidade e retorna ao modo por parte quando o fundo se estabiliza.

Em **Itens para colorir**, escolha individualmente data e hora, ícones de notificação, ícones de rede/status e bateria com porcentagem. O ponto de notificações excedentes acompanha os ícones de notificação. A porcentagem e o ícone de carregamento se adaptam ao fundo e ao preenchimento da bateria para maior contraste.

Abra **Configurações avançadas** para ajustar duração do fade, taxa máxima de atualização, análise de fundo e redução de cintilação (os valores atuais continuam visíveis com a seção fechada). A opção experimental de 30 Hz aumenta carga e consumo de bateria. Com a tela apagada ou bloqueada, a captura é pausada, evitando IPC desnecessário em repouso e reprocessamento de quadros inalterados. Em fundos estáticos, economia de energia ou conteúdo protegido, o intervalo aumenta gradualmente (até 2 segundos) para economizar bateria.

## Exibição e movimento

### Bateria

É possível configurar o modo somente ícone separadamente para a barra de status e o painel rápido. **Para ver apenas o ícone na barra de status e mostrar a porcentagem ao puxar o painel, selecione apenas “Barra de status”.**

- **Barra de status**: tela inicial, apps e tela de bloqueio.
- **Painel rápido**: cabeçalho do painel rápido e da central de notificações.

Onde o modo somente ícone estiver ativo, os símbolos de carregamento e economia de energia aparecem centralizados na bateria, e o número permanece oculto mesmo na animação inicial de carregamento.

No Android 17, **Mostrar barra de status durante a animação de carregamento** vem ativado por padrão, mantendo relógio e notificações visíveis enquanto os ícones ao redor acompanham a expansão e contração da bateria.

### Animações e acompanhamento

A barra de status acompanha a Tela inicial da One UI ao abrir/fechar apps, abrir Recentes, cancelar gestos no meio e usar ajustes do Home Up.

No Android 17 em modo retrato, é possível deslocar os ícones da direita para abrir espaço aos indicadores de câmera/microfone e ampliar levemente o ponto verde. Desativar o retorno ao layout padrão em espaços apertados pode causar sobreposição.

### Ícones e velocidade de rede

Permite escolher o método de correção de ícones de notificação. No Android 17, ao selecionar **Ícones de rede e status** em **Cores**, também é possível ajustar o espaçamento entre o número e a unidade da velocidade de rede e redefini-lo para o padrão.

## Status e solução de problemas

Verifique o status do módulo e o acesso root em **Status**, e abra **Status detalhado** para selecionar e copiar o relatório. No Android 16+, **Ferramentas de desenvolvimento e teste** oferece fundos de teste e alternância preto/branco no relógio. Imagens de fundo só são salvas quando **Salvar logs de diagnóstico e imagem de fundo** está ativado.

### Proteção contra travamentos

O CrashGuard ignora travamentos em segundo plano (ANR) na contagem de falhas e redefine automaticamente a proteção quando o módulo ou um app alvo é atualizado.

Se a chave principal estiver bloqueada pela proteção contra travamentos, resolva a causa e redefina em **Status → Proteção contra travamentos** (recarregar exige root). Se a redefinição ficar pendente, reinicie o aparelho e reative a chave principal. Para desativar por completo, desmarque no Vector e recarregue os alvos.

### Compatibilidade e leveza

Para lidar com diferenças entre versões da SystemUI e da Tela inicial da One UI, o módulo usa DexKit para localizar classes e métodos dinamicamente e a biblioteca compartilhada `xposed-runtime-kit` para proteção contra falhas e desotimização. Processos auxiliares fora do escopo são desconectados imediatamente.

O APK de lançamento suporta apenas `arm64-v8a`, usando R8 para compactar código e recursos, mantendo apenas os 10 idiomas suportados e removendo metadados desnecessários para reduzir o tamanho do APK e o uso de memória DEX.

## Sobre

### Configurações do app

- **Idioma do app**: segue o idioma do sistema ou permite escolher entre os 10 idiomas suportados.
- **Tema**: Automático, Claro ou Escuro.
- **Material You**: ativado por padrão em aparelhos compatíveis para aplicar cores dinâmicas do papel de parede; quando desativado ou sem suporte, usa o tema azul padrão.
- **Iniciar automaticamente após reiniciar**: ativado por padrão, preparando as configurações salvas após o primeiro desbloqueio; mesmo desativado, as opções são aplicadas ao abrir um app compatível.

### Licenças

Acesse **Sobre → Licenças** para visualizar em tela cheia a [licença MIT](../LICENSE) do aplicativo e as bibliotecas de código aberto, com busca por nome, ID, licença ou versão e cópia do texto.

## Idiomas suportados

A interface do app e as telas de configuração oferecem suporte a 10 idiomas:

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Você pode alternar o idioma diretamente no seletor interno em **Sobre → Idioma do app**, bem como pelas configurações de idioma por aplicativo do Android 13+ (**Configurações → Aplicativos → Galaxy Adaptive Bar → Idioma**).

## Limitações e suporte

Projetado para tela única em orientação retrato. Modo paisagem, tela dividida, DeX e alguns efeitos do Home Up podem ter comportamento diferente. Telas protegidas ou fundos não analisáveis usam as cores originais.

Relate problemas em [Issues](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/issues) informando o modelo do dispositivo, versões do OS e dos apps alvo e passos para reproduzir.

Galaxy Adaptive Bar não é um aplicativo oficial da Samsung.

[Catálogo de apps OneUI Mods](https://github.com/OneUI-Mods)

## Apoie o desenvolvimento

Se este projeto é útil para você, considere apoiar meu trabalho pelo [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoie o desenvolvimento](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
