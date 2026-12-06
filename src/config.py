"""Agent configuration loaded from environment variables."""

from dataclasses import dataclass

from dotenv import load_dotenv


@dataclass
class Config:
    gemini_api_key: str
    claude_api_key: str = ""
    openai_api_key: str = ""
    deepseek_api_key: str = ""
    nvidia_api_key: str = ""
    llm_model: str = "deepseek"
    deepseek_model: str = "deepseek-chat"
    nvidia_model: str = "meta/llama-3.1-70b-instruct"
    safety_mode: str = "strict"
    max_steps_per_task: int = 30
    step_timeout_seconds: int = 10
    environment: str = "auto"
    log_level: str = "INFO"
    log_file: str = "lldroid.log"

    @classmethod
    def from_env(cls, env_path: str | None = None) -> "Config":
        if env_path:
            load_dotenv(env_path)
        else:
            load_dotenv()

        import os

        return cls(
            gemini_api_key=os.getenv("GEMINI_API_KEY", ""),
            claude_api_key=os.getenv("CLAUDE_API_KEY", ""),
            openai_api_key=os.getenv("OPENAI_API_KEY", ""),
            deepseek_api_key=os.getenv("DEEPSEEK_API_KEY", ""),
            nvidia_api_key=os.getenv("NVIDIA_API_KEY", ""),
            llm_model=os.getenv("LLM_MODEL", "deepseek"),
            deepseek_model=os.getenv("DEEPSEEK_MODEL", "deepseek-chat"),
            nvidia_model=os.getenv("NVIDIA_MODEL", "meta/llama-3.1-70b-instruct"),
            safety_mode=os.getenv("SAFETY_MODE", "strict"),
            max_steps_per_task=int(os.getenv("MAX_STEPS_PER_TASK", "30")),
            step_timeout_seconds=int(os.getenv("STEP_TIMEOUT_SECONDS", "10")),
            environment=os.getenv("ENVIRONMENT", "auto"),
            log_level=os.getenv("LOG_LEVEL", "INFO"),
            log_file=os.getenv("LOG_FILE", "lldroid.log"),
        )
