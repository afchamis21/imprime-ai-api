# Imprime AI - API

Esta é a API backend do projeto **Imprime AI**, desenvolvida em Java utilizando o framework **Spring Boot**.

## 🛠️ Tecnologias Utilizadas

- **Java 25**
- **Spring Boot** (WebMVC, Data JPA, Security)
- **Banco de Dados Oracle** (via Docker)
- **Flyway** (Migrations de Banco de Dados)
- **Autenticação:** JWT (JSON Web Tokens) e BCrypt
- **Gerenciamento de Dependências:** Maven Wrapper

## 🚀 Como Rodar o Projeto Localmente

### Pré-requisitos
- Ter o **Docker** e **Docker Compose** instalados na sua máquina.
- Ter o **JDK 25** instalado para poder compilar e rodar a aplicação.

### Passo 1: Subir o Banco de Dados (Oracle)
O projeto depende de um banco de dados Oracle livre (Free) que já está pré-configurado no arquivo `docker-compose.yaml`.

Abra o terminal na pasta raiz do projeto (`imprime-ai-api`) e execute:

```bash
docker compose up -d
```

> **Nota:** A flag `-d` roda o contêiner em segundo plano. A primeira vez pode demorar alguns minutos para fazer o download da imagem do Oracle e inicializar o banco completamente.

### Passo 2: Executar a Aplicação Spring Boot

Após o banco de dados estar rodando e pronto para receber conexões, inicie a aplicação Spring Boot utilizando o Maven Wrapper (que já vem embutido no projeto).

**No Linux / WSL / macOS:**
```bash
./mvnw clean spring-boot:run -Dspring-boot.run.profiles=dev
```

**No Windows (PowerShell / CMD):**
```powershell
.\mvnw.cmd spring-boot:run
```

### O que acontece em seguida?
1. O **Flyway** será acionado e criará ou atualizará todas as tabelas e esquemas necessários no banco de dados automaticamente de acordo com as *migrations* do projeto.
2. O servidor web vai iniciar e a API estará pronta para receber requisições.

### Provedor de e-mail em desenvolvimento

No perfil `dev`, defina `MAIL_PROVIDER` no `.env` local ou no ambiente em que a API roda.
O `.envrc` já carrega o `.env` quando você usa o `direnv`.

| `MAIL_PROVIDER` | Comportamento |
| --- | --- |
| `mailpit` (padrão) | Captura os e-mails localmente. Inicie o serviço com `docker compose up -d mailpit` e abra `http://localhost:8025`. |
| `resend` | Envia pelo Resend. Configure `RESEND_API_KEY` e use um `MAIL_FROM_ADDRESS` de um domínio verificado. [Documentação do Resend](https://resend.com/docs/send-with-java) |

Depois de configurar as credenciais, basta alterar `MAIL_PROVIDER` e reiniciar a API para alternar entre os dois.

## 📖 Documentação da API (Swagger / OpenAPI)

Com a aplicação em execução, a documentação interativa da API pode ser acessada através do **Swagger UI**:

- **Swagger UI:** `http://localhost:8080/swagger-ui/index.html` (ou `http://localhost:8080/swagger-ui.html`)
- **Especificação OpenAPI (JSON):** `http://localhost:8080/v3/api-docs`
- **Especificação OpenAPI (YAML):** `http://localhost:8080/v3/api-docs.yaml`

> **Dica:** Para testar endpoints protegidos no Swagger UI, execute primeiro `/auth/login` ou `/auth/register`, copie o valor de `data.accessToken.token` e clique no botão **Authorize** no topo da página.

## 🛑 Parando os Serviços

Para parar a execução da API, basta pressionar `Ctrl + C` no terminal onde o Spring Boot está rodando.

Para desligar e remover o contêiner do banco de dados Oracle, execute o seguinte comando na mesma pasta:
```bash
docker compose down
```

### 🐧 Rodando novamente as migrations pelo Flyway

```bash
./mvnw flyway:clean flyway:migrate -Dflyway.cleanDisabled=false
```
