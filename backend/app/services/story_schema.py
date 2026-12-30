from datetime import date
from uuid import UUID

from pydantic import BaseModel, Field, field_validator, model_validator


class StoryLine(BaseModel):
    id: UUID
    date: date
    text: str = Field(min_length=1, max_length=3000)

    @field_validator("text")
    @classmethod
    def valid_text(cls, value: str) -> str:
        if not value.strip() or len(value.encode("utf-16-le")) > 6000:
            raise ValueError("文字为空或超过 3000 字")
        return value


class PhotoStory(BaseModel):
    caption: StoryLine | None = None
    notes: list[StoryLine] = Field(max_length=1000)

    @model_validator(mode="after")
    def valid_lines(self):
        lines = ([self.caption] if self.caption else []) + self.notes
        if len({line.id for line in lines}) != len(lines):
            raise ValueError("重复的文字编号")
        if sum(len(line.text.encode()) for line in lines) > 512 * 1024:
            raise ValueError("单张照片故事过长")
        return self
